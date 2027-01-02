package dev.minebot.bot;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.UUID;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import net.minecraft.SharedConstants;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class OwnerLimitsTest {
    @TempDir Path world;
    private final UUID owner = UUID.randomUUID();

    @BeforeAll static void detectVersion() {
        SharedConstants.tryDetectVersion();
    }

    private BotRegistry load(Path file, ProfileStore profiles) throws IOException {
        return BotRegistry.load(file, world.getFileName().toString(), profiles, new BodyIdentity(world));
    }

    @Test void endpointsAndInvalidUpdatesAreIsolatedByOwnerAndWorld() throws IOException {
        var other = UUID.randomUUID();
        Path file = Files.writeString(world.resolve("bots.json"), "{\"bots\":[]}");
        try (var profiles = ProfileStore.open(world)) {
            var limits = load(file, profiles);
            assertEquals(1, limits.limit(owner));
            for (int value : new int[]{0, 1, 2, 64, 65, 254, 255}) {
                limits.setLimit(owner, value).toCompletableFuture().join();
                assertEquals(value, limits.limit(owner));
                assertEquals(1, limits.limit(other));
            }
            for (int bad : new int[]{-1, 256, Integer.MIN_VALUE, Integer.MAX_VALUE})
                assertThrows(IllegalArgumentException.class, () -> limits.setLimit(owner, bad));
            assertThrows(IllegalArgumentException.class, () -> limits.setLimit(new UUID(0, 0), 10));
            try (var second = ProfileStore.open(world.resolve("another-save"))) {
                var independent = BotRegistry.load(file, "another-save", second, new BodyIdentity(world.resolve("another-save")));
                assertEquals(1, independent.limit(owner));
                independent.setLimit(owner, 0).toCompletableFuture().join();
                assertEquals(255, limits.limit(owner));
            }
        }
        try (var profiles = ProfileStore.open(world)) {
            var limits = load(file, profiles);
            assertEquals(255, limits.limit(owner));
            limits.resetLimit(owner).toCompletableFuture().join();
        }
        try (var profiles = ProfileStore.open(world)) {
            assertEquals(1, load(file, profiles).limit(owner));
        }
    }

    @Test void ownerOrderControlsFreezeEvenAfterRenamesAndReload() throws IOException {
        Path file = LocalRegistration.prepare(world, owner);
        var ids = new ArrayList<BotId>();
        try (var profiles = ProfileStore.open(world)) {
            var limits = load(file, profiles);
            limits.setLimit(owner, 5).toCompletableFuture().join();
            for (var name : List.of("Atlas", "Nova", "River", "Ash", "Echo"))
                ids.add(limits.create(owner, name).toCompletableFuture().join());
            limits.renameAsync(owner, ids.getFirst(), "Zulu").toCompletableFuture().join();
            for (int cap : new int[]{2, 0, 4, 6}) {
                limits.setLimit(owner, cap).toCompletableFuture().join();
                assertEquals(ids, limits.roster(owner));
                for (int i = 0; i < 5; i++) assertEquals(i >= cap, limits.frozen(owner, ids.get(i)));
                if (cap < 5) assertThrows(IllegalArgumentException.class, () -> limits.create(owner, "Sixth"));
            }
            limits.resetLimit(owner).toCompletableFuture().join();
        }
        try (var profiles = ProfileStore.open(world)) {
            var registry = load(file, profiles);
            assertEquals(ids, registry.roster(owner));
            assertEquals(ids, registry.resolve(owner, "Zulu,Nova,River,Ash,Echo"));
            assertTrue(registry.frozen(owner, ids.get(1)));
            assertTrue(registry.frozen(UUID.randomUUID(), ids.getFirst()));
            assertFalse(registry.frozen(owner, ids.getFirst()));
        }
    }

    @Test void fullLocalRosterPersistsAndRejectsThe256thRegistration() throws IOException {
        Path file = LocalRegistration.prepare(world, owner);
        var ids = new ArrayList<BotId>();
        try (var profiles = ProfileStore.open(world)) {
            var registry = load(file, profiles);
            registry.setLimit(owner, 255).toCompletableFuture().join();
            for (int i = 1; i <= 255; i++) {
                ids.add(registry.create(owner, "Bot" + i).toCompletableFuture().join());
                if (i == 65) assertEquals(ids, registry.roster(owner));
            }
            assertThrows(IllegalArgumentException.class, () -> registry.create(owner, "Overflow"));
        }
        try (var profiles = ProfileStore.open(world)) {
            var registry = load(file, profiles);
            assertEquals(ids, registry.resolve(owner, "all"));
            assertEquals(ids, registry.registrations().stream().map(BotRegistry.Binding::id).toList());
            assertFalse(registry.frozen(owner, ids.getLast()));
            assertThrows(IllegalArgumentException.class, () -> registry.create(owner, "Overflow"));
        }
    }

    @Test void failedLimitCommitKeepsOldValueAndReleasesReservation() throws IOException {
        Path file = LocalRegistration.open(world, owner, "MineBot");
        try (var profiles = ProfileStore.open(world)) {
            var registry = load(file, profiles);
            Path obstacle = Files.createDirectory(file.resolveSibling("local.json.tmp"));
            var saving = registry.setLimit(owner, 2).toCompletableFuture();
            assertThrows(CompletionException.class, saving::join);
            assertEquals(1, registry.limit(owner));
            assertThrows(IllegalArgumentException.class, () -> registry.create(owner, "Over"));
            Files.delete(obstacle);
            registry.setLimit(owner, 2).toCompletableFuture().join();
            registry.create(owner, "Allowed").toCompletableFuture().join();
        }
        assertEquals(file, LocalRegistration.open(world, owner, "Allowed"));
    }

    @Test void failedReplacementKeepsTheOriginalAndCanBeRetried() throws Exception {
        Path file = LocalRegistration.open(world, owner, "MineBot");
        Path temp = file.resolveSibling("local.json.tmp");
        try (var store = ProfileStore.open(world)) {
            var registry = load(file, store);
            registry.setLimit(owner, 2).toCompletableFuture().join();
            var nova = registry.create(owner, "Nova").toCompletableFuture().join();
            byte[] original = Files.readAllBytes(file);
            if (java.io.File.separatorChar == '\\') {
                // A reader on Windows can block replacement even though all prior validation succeeded.
                var noDelete = (java.nio.file.OpenOption) Class.forName("com.sun.nio.file.ExtendedOpenOption")
                        .getField("NOSHARE_DELETE").get(null);
                try (var lock = FileChannel.open(file, StandardOpenOption.READ, noDelete)) {
                    assertThrows(CompletionException.class, () -> registry.resetLimit(owner).toCompletableFuture().join());
                }
            } else {
                // POSIX permits replacing open files. A directory at the destination also fails at move.
                Path held = Files.move(file, world.resolve("original"));
                Files.createDirectory(file);
                assertThrows(IOException.class, () -> ProfileStore.replace(file, ProfileStore.readObject(held)));
                Files.delete(file);
                Files.move(held, file);
            }
            assertFalse(Files.exists(temp), "failed replacement leaked an orphan temp");
            assertEquals(2, registry.limit(owner));
            assertFalse(registry.frozen(owner, nova));
            assertArrayEquals(original, Files.readAllBytes(file));
            assertEquals(file, LocalRegistration.prepare(world, owner));
            registry.resetLimit(owner).toCompletableFuture().join();
            assertEquals(1, registry.limit(owner));
            assertTrue(registry.frozen(owner, nova));
        }
    }

    @Test void replacementNeverTruncatesOrCleansUpSomeoneElsesTemp() throws IOException {
        Path file = LocalRegistration.prepare(world, owner);
        Path temp = Files.writeString(file.resolveSibling("local.json.tmp"), "preserve");
        byte[] original = Files.readAllBytes(file);
        assertThrows(IOException.class, () -> ProfileStore.replace(file, new com.google.gson.JsonObject()));
        assertEquals("preserve", Files.readString(temp));
        assertArrayEquals(original, Files.readAllBytes(file));
        assertThrows(IOException.class, () -> LocalRegistration.prepare(world, owner));
    }

    @Test void freezeReceiptsWaitForPersistenceAndExplainManualRejoinOnFailure() {
        for (boolean saved : List.of(false, true)) {
            var write = new CompletableFuture<Void>();
            var messages = new ArrayList<String>();
            SessionManager.reportFreeze(write, Runnable::run, 1, messages::add);
            assertTrue(messages.isEmpty(), "reported a freeze before the write completed");
            if (saved) write.complete(null);
            else write.completeExceptionally(new IOException("storage busy"));
            assertEquals(1, messages.size());
            String text = messages.getFirst();
            assertEquals(saved, text.contains("frozen"));
            if (!saved) {
                assertTrue(text.contains("limit") && text.contains("unchanged"), text);
                assertTrue(text.contains("/minebot bot join <name>"), text);
            }
        }
    }

    @Test void firstMigrationLocksRegistrationOrderAcrossOperatorReordering() throws IOException {
        var first = new BotId(UUID.randomUUID());
        var second = new BotId(UUID.randomUUID());
        String row = """
                {"world":"save","id":"%s","owner":"%s","body":"%s","name":"%s",
                 "camp":{"dimension":"minecraft:overworld","x":5,"y":70,"z":-7}}
                """;
        String atlas = row.formatted(first.value(), owner, UUID.randomUUID(), "Atlas");
        String nova = row.formatted(second.value(), owner, UUID.randomUUID(), "Nova");
        for (String rows : List.of(atlas + "," + nova, nova + "," + atlas)) {
            var file = Files.writeString(world.resolve("bots.json"), "{\"bots\":[" + rows + "]}");
            try (var store = ProfileStore.open(world)) {
                var registry = BotRegistry.load(file, "save", store, (b, alias) -> BotRegistry.Verdict.VERIFIED);
                assertEquals(List.of(first, second), registry.resolve(owner, "all"));
            }
        }
    }
}
