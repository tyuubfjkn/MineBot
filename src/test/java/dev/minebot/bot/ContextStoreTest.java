package dev.minebot.bot;

import com.google.gson.JsonParser;
import dev.minebot.bot.ContextStore.Entry;
import dev.minebot.bot.ContextStore.Key;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ContextStoreTest {
    @TempDir Path world;
    private final UUID owner = UUID.randomUUID();
    private final BotId a = new BotId(UUID.randomUUID()), b = new BotId(UUID.randomUUID());
    private final String provider = "a".repeat(64);
    private final Key solo = new Key(provider, owner, Set.of(a));
    private final Key team = new Key(provider, owner, Set.of(a, b));
    private final Key other = new Key("b".repeat(64), owner, Set.of(a));
    private final Key visitor = new Key(provider, UUID.randomUUID(), Set.of(a));
    private final Entry entry = new Entry(8192, List.of("preference: 靠左走", "task: mine_iron target=5 paused",
            "verified: broken=3, placed=0, collected=2, delivered=0"));
    private final Entry empty = new Entry(65536, List.of());
    private Path file() { return world.resolve("minebot-context-local.json"); }

    @Test void restartScopesAndClear() throws IOException {
        try (var store = ContextStore.open(world, true)) {
            assertTrue(store.healthy());
            assertEquals(empty, store.get(solo));
            store.put(solo, entry);
            assertEquals(empty, store.get(team));
            assertEquals(empty, store.get(visitor));
            assertEquals(empty, store.get(other));
            store.put(team, entry);
            store.put(other, entry);
            store.put(visitor, entry);
        }
        try (var store = ContextStore.open(world, true);
             var remote = ContextStore.open(world, false);
             var unrelated = ContextStore.open(Files.createDirectory(world.resolve("second")), true)) {
            assertEquals(entry, store.get(solo));
            assertEquals(empty, remote.get(solo));
            assertEquals(empty, unrelated.get(solo));
            assertEquals(entry, store.get(new Key(provider, owner, new LinkedHashSet<>(List.of(b, a)))));
            for (int i = 0; i < 80; i++) store.put(solo, new Entry(8192 + i, entry.notes()));
            store.clear(owner, Set.of(a));
            assertEquals(empty, store.get(other));
            assertEquals(entry, store.get(visitor));
        }
        try (var store = ContextStore.open(world, true)) {
            assertTrue(store.healthy());
            assertEquals(empty, store.get(solo));
            assertEquals(empty, store.get(other));
            assertEquals(entry, store.get(team));
            assertEquals(entry, store.get(visitor));
        }
        assertFalse(Files.exists(world.resolve("minebot")), "Keep the profile/registration directory untouched");
    }

    @Test void invalidOrUnknownDataIsLeftAloneAndNeverPartiallyRestored() throws IOException {
        try (var store = ContextStore.open(world, true)) {
            store.put(solo, entry);
            store.put(team, entry);
        }
        var valid = Files.readString(file());
        var doc = JsonParser.parseString(valid).getAsJsonObject();
        doc.addProperty("extra", "unexpected");
        for (String bad : List.of(doc.toString(), valid.replace("靠左走", "https://example.org"),
                valid.replace("8192", "8193.5"), valid.replace("8192", "1e1000000"),
                valid.replace("8192", "\"8192\""), valid.replace(provider, "z".repeat(64)),
                valid.replace("preference:", "instruction:"), "{\"x\":1,\"x\":2}", "{")) {
            assertNotEquals(valid, bad);
            Files.writeString(file(), bad);
            try (var store = ContextStore.open(world, true)) {
                assertFalse(store.healthy());
                assertEquals(empty, store.get(solo));
                assertEquals(empty, store.get(team));
                store.put(solo, entry);
            }
            assertEquals(bad, Files.readString(file()));
        }
    }

    @Test void rejectsUnboundedOrSecretDataAndFreezesCollections() {
        var mutable = new ArrayList<>(entry.notes());
        var saved = new Entry(65536, mutable);
        mutable.clear();
        assertEquals(entry.notes(), saved.notes());
        assertThrows(IllegalArgumentException.class, () -> new Entry(8191, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Entry(65537, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new Key("", owner, Set.of(a)));
        assertThrows(IllegalArgumentException.class, () -> new Key(provider, owner, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new Entry(8192, Collections.nCopies(65, "preference: x")));
        for (String bad : List.of("plain chat", "task: do anything", "verified: buy me",
                "preference: " + "树".repeat(320), "preference: " + UUID.randomUUID(),
                "preference: /op Alice", "preference: sk-fake-test-material",
                "preference: 100, 25, -43", "preference: https://example.net", "preference: abc\nnext")) {
            assertThrows(IllegalArgumentException.class, () -> new Entry(8192, List.of(bad)), bad);
        }
    }

    @Test void obstructedAtomicWriteKeepsPriorFileAndForeignTemp() throws IOException {
        try (var store = ContextStore.open(world, true)) { store.put(solo, entry); }
        var tmp = file().resolveSibling(file().getFileName() + ".tmp");
        Files.writeString(tmp, "foreign");
        var store = ContextStore.open(world, true);
        store.clear(owner, Set.of(a));
        store.close();
        assertFalse(store.healthy());
        assertEquals("foreign", Files.readString(tmp));
        assertThrows(IllegalStateException.class, () -> store.put(solo, entry));
        try (var reloaded = ContextStore.open(world, true)) {
            assertEquals(entry, reloaded.get(solo));
        }
    }

    @Test void redirectsAndOversizedFilesAreNotReadOrOverwritten() throws IOException {
        try (var channel = java.nio.channels.FileChannel.open(file(), java.nio.file.StandardOpenOption.CREATE_NEW,
                java.nio.file.StandardOpenOption.WRITE)) {
            channel.position(17 * 1024 * 1024).write(java.nio.ByteBuffer.wrap(new byte[]{1}));
        }
        try (var store = ContextStore.open(world, true)) { assertFalse(store.healthy()); }
        assertEquals(17 * 1024 * 1024 + 1, Files.size(file()));
        Files.delete(file());
        Path external = Files.writeString(world.resolve("external"), "unrelated");
        try {
            Files.createSymbolicLink(file(), external);
        } catch (IOException | UnsupportedOperationException notSupported) {
            Files.createDirectory(file());
        }
        try (var store = ContextStore.open(world, true)) {
            assertFalse(store.healthy());
            store.put(solo, entry);
        }
        assertEquals("unrelated", Files.readString(external));
        assertFalse(Files.isRegularFile(file(), java.nio.file.LinkOption.NOFOLLOW_LINKS));
    }
}
