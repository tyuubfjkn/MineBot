package dev.minebot.bot;

import com.google.gson.JsonParser;
import dev.minebot.bot.ContextStore.Entry;
import dev.minebot.bot.ContextStore.Key;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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

    @Test void closeDrainsClearAndLaterEditsBehindAnOlderSnapshot() throws Exception {
        var captured = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var store = ContextStore.open(world, true, (path, snapshot) -> {
            captured.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("Writer gate timed out");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
            ProfileStore.replace(path, snapshot);
        });
        try (store) {
            CompletableFuture<Void> closing;
            try {
                store.put(solo, entry);
                assertTrue(captured.await(5, TimeUnit.SECONDS));
                assertEquals(ContextStore.Persistence.PENDING, store.persistence());
                store.clear(owner, Set.of(a));
                store.put(team, entry);
                assertEquals(ContextStore.Persistence.PENDING, store.persistence());
                closing = CompletableFuture.runAsync(store::close);
                // Observe the public closed state while the old snapshot is still blocked.
                long started = System.nanoTime();
                assertThrows(IllegalStateException.class, () -> {
                    while (System.nanoTime() - started < TimeUnit.SECONDS.toNanos(5)) {
                        store.put(team, entry);
                        Thread.yield();
                    }
                });
                assertFalse(closing.isDone());
            } finally {
                release.countDown();
            }
            closing.get(5, TimeUnit.SECONDS);
            assertTrue(store.healthy());
            assertEquals(ContextStore.Persistence.SYNCED, store.persistence());
            try (var reopened = ContextStore.open(world, true)) {
                assertTrue(reopened.healthy());
                assertEquals(empty, reopened.get(solo));
                assertEquals(entry, reopened.get(team));
            }
        }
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
                "preference: 100, 25, -43", "preference: https://example.net", "preference: abc\nnext",
                "preference: \u00a0", "preference: Ｃ：＼files")) {
            assertThrows(IllegalArgumentException.class, () -> new Entry(8192, List.of(bad)), bad);
        }
    }

    @Test void rejectsIdentifyingPreferencesBeforeSaving() {
        for (String value : List.of("玩家名=Alice", "我的昵称是小明", "叫我小明", "我的ＩＤ是Alex",
                "player name Alice", "UsEr_NaMe: Alex", "my name is Alex", "Call me Alice",
                "owner=Alex", "player Alice", "user alice_123", "contact @Alex", "ＵＵＩＤ：abcd",
                "player alice is my teammate", "user cedar helped me", "owner willow built my house",
                "ＰｌａｙｅｒＮａｍｅ＝Ａｌｉｃｅ", "ＸＵＩＤ：123", "我的ＱＱ是12345", "昵称：小明",
                "home X 12 Y 64 Z -37", "家在Ｘ＝１２，Ｚ＝－３７", "Y: -12", "坐标 12、64、-37",
                "base (12.5; 64; -37)", "192.0.2.42:25565", "2001:db8::1", "play.example.org",
                "ftp://example.org", "地址ｈｔｔｐｓ：／／example.org", "运行／ｏｐ Alice", "执行/tp Alice",
                "密\u200b码=abc", "access_key=abc")) {
            assertThrows(IllegalArgumentException.class, () -> new Entry(8192, List.of("preference: " + value)), value);
        }
        var safe = List.of("preference: 走左边，留 3 个火把。", "preference: Keep 2 blocks away from players.",
                "preference: Prefer oak bridges", "preference: 优先保护玩家", "preference: Stay near the player",
                "preference: Follow the player closely", "preference: Player safety first");
        assertEquals(safe, new Entry(8192, safe).notes());
    }

    @Test void rejectsIdentifyingPreferencesOnLoadWithoutOverwritingTheFile() throws IOException {
        try (var store = ContextStore.open(world, true)) {
            store.put(team, entry);
            store.put(solo, entry);
        }
        var doc = JsonParser.parseString(Files.readString(file())).getAsJsonObject();
        var notes = doc.getAsJsonArray("scopes").get(1).getAsJsonObject().getAsJsonArray("notes");
        for (String value : List.of("玩家名=Alice", "home X 12 Y 64 Z -37", "ＰｌａｙｅｒＮａｍｅ＝Alex",
                "192.0.2.42", "运行／ｏｐ Alice", "play.example.org", "player alice is my teammate",
                "基地坐标 123, -456", "base coords (85, -136)")) {
            notes.set(0, new com.google.gson.JsonPrimitive("preference: " + value));
            String corrupt = doc.toString();
            Files.writeString(file(), corrupt);
            try (var store = ContextStore.open(world, true)) {
                assertFalse(store.healthy(), value);
                assertEquals(empty, store.get(team));
                assertEquals(empty, store.get(solo));
                store.put(team, entry);
            }
            assertEquals(corrupt, Files.readString(file()));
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
