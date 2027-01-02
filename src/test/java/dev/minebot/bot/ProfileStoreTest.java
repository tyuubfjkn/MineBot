package dev.minebot.bot;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import net.minecraft.SharedConstants;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ProfileStoreTest {
    @TempDir Path root;
    private final UUID owner = new UUID(0, 1);
    private final ProfileStore.Texture texture = new ProfileStore.Texture(new UUID(0, 2), "value", "signature");

    @BeforeAll static void version() {
        SharedConstants.tryDetectVersion();
    }

    private BotRegistry load(Path file, ProfileStore store) throws IOException {
        return BotRegistry.load(file, root.getFileName().toString(), store,
                (binding, name) -> BotRegistry.Verdict.VERIFIED);
    }

    // membership(false) shares the FIFO writer without reserving an append or touching any files.
    private static CompletableFuture<Void> pause(ProfileStore store, CountDownLatch release) {
        return store.membership(false, () -> {
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("Writer gate timed out");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
        }).toCompletableFuture();
    }

    @Test void eachReceiptPublishesOnlyItsOwnNameEvenWithTextureAndResetQueued() throws IOException {
        Path file = LocalRegistration.open(root, owner, "MineBot");
        BotRegistry.Binding original;
        try (var store = ProfileStore.open(root)) {
            var registry = load(file, store);
            var id = registry.resolve(owner, "MineBot").getFirst();
            original = registry.binding(owner, id);
            assertNotEquals(original.name(), original.defaultName());
            var beforeRename = new CountDownLatch(1);
            var beforeReset = new CountDownLatch(1);
            try {
                var first = pause(store, beforeRename);
                var rename = registry.renameAsync(owner, id, "Ｎｏｖａ").toCompletableFuture();
                assertFalse(rename.isDone());
                assertEquals("MineBot", registry.displayName(owner, id));
                assertEquals(Map.of(id, "MineBot"), registry.localRoster(owner));
                var skin = store.saveTextureAsync(id, "Copper", texture).toCompletableFuture();
                var second = pause(store, beforeReset);
                var reset = registry.renameLocal(owner, id, null).toCompletableFuture();

                beforeRename.countDown();
                first.join();
                rename.join();
                skin.join();
                assertFalse(reset.isDone());
                assertEquals("Nova", registry.displayName(owner, id));
                assertEquals(Map.of(id, "Nova"), registry.localRoster(owner));
                assertEquals(original, registry.binding(owner, id));

                beforeReset.countDown();
                second.join();
                reset.join();
                assertEquals("MineBot", registry.displayName(owner, id));
                assertEquals(List.of(id), registry.resolve(owner, "MineBot"));
                assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "Nova"));
                assertEquals(original, registry.binding(owner, id));
                assertEquals(new ProfileStore.Profile(null, "Copper", texture), store.get(id));
            } finally {
                beforeRename.countDown();
                beforeReset.countDown();
            }
        }
        try (var store = ProfileStore.open(root)) {
            var registry = load(file, store);
            assertEquals(original, registry.binding(owner, original.id()));
            assertEquals("MineBot", registry.displayName(owner, original.id()));
            assertEquals(new ProfileStore.Profile(null, "Copper", texture), store.get(original.id()));
        }
    }

    @Test void anotherBodyCannotClaimEitherVisibleOrPendingAliasUntilCommit() throws IOException {
        Path file = LocalRegistration.open(root, owner, "MineBot");
        try (var store = ProfileStore.open(root)) {
            var registry = load(file, store);
            var first = registry.resolve(owner, "MineBot").getFirst();
            registry.setLimit(owner, 2).toCompletableFuture().join();
            var second = registry.addLocal(owner).toCompletableFuture().join();
            registry.renameAsync(owner, first, "Atlas").toCompletableFuture().join();
            var release = new CountDownLatch(1);
            var gate = pause(store, release);
            CompletableFuture<Void> rename;
            try {
                rename = registry.renameAsync(owner, first, "River").toCompletableFuture();
                assertFalse(rename.isDone());
                assertEquals("Atlas", registry.displayName(owner, first));
                assertEquals(List.of(first), registry.resolve(owner, "Atlas"));
                assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "River"));
                assertEquals("Nova", registry.displayName(owner, second));
                assertEquals(Map.of(first, "Atlas", second, "Nova"), registry.localRoster(owner));
                for (var name : List.of("ＲＩＶＥＲ", "ＡＴＬＡＳ"))
                    assertThrows(IllegalArgumentException.class, () -> registry.rename(owner, second, name), name);
                assertEquals(List.of(second), registry.resolve(owner, "Nova"));
            } finally {
                release.countDown();
            }
            gate.join();
            rename.join();
            assertEquals("River", registry.displayName(owner, first));
            assertEquals(List.of(first, second), registry.resolve(owner, "River,Nova"));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "Atlas"));
            registry.renameAsync(owner, second, "Atlas").toCompletableFuture().join();
            assertEquals(List.of(second, first), registry.resolve(owner, "Atlas,River"));
            assertEquals(Map.of(first, "River", second, "Atlas"), registry.localRoster(owner));
        }
    }

    @Test void failedRenameCannotLeakIntoCurrentTickOrAuthorizeNextOperation() throws IOException {
        Path file = LocalRegistration.open(root, owner, "MineBot");
        Path tmp = file.resolveSibling("profiles.json.tmp");
        BotRegistry.Binding original;
        var store = ProfileStore.open(root);
        try {
            var registry = load(file, store);
            var id = registry.resolve(owner, "MineBot").getFirst();
            original = registry.binding(owner, id);
            store.saveTextureAsync(id, "Copper", texture).toCompletableFuture().join();
            registry.renameAsync(owner, id, "Atlas").toCompletableFuture().join();
            store.beginTick();
            Files.createDirectory(tmp);
            var failed = registry.renameAsync(owner, id, "Ghost").toCompletableFuture();
            assertInstanceOf(UncheckedIOException.class, assertThrows(CompletionException.class, failed::join).getCause());
            assertTrue(store.writeFailed());
            assertEquals("Atlas", registry.displayName(owner, id));
            assertEquals(Map.of(id, "Atlas"), registry.localRoster(owner));
            assertEquals(original, registry.binding(owner, id));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "Ghost"));
            assertThrows(IllegalArgumentException.class, () -> registry.rename(owner, id, "Next"));
            store.beginTick();
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "all"));
            assertThrows(IllegalArgumentException.class, () -> registry.binding(owner, id));
            assertThrows(IllegalArgumentException.class, () -> registry.displayName(owner, id));
            assertEquals("Atlas", registry.bodyName(original));
            var replacement = new BotRegistry.Binding(id, owner, UUID.randomUUID(), original.name(), original.camp());
            assertThrows(IllegalArgumentException.class, () -> registry.bodyName(replacement));
        } finally {
            if (store.writeFailed()) assertThrows(CompletionException.class, store::close);
            else store.close();
        }
        Files.delete(tmp);
        try (var recovered = ProfileStore.open(root)) {
            var registry = load(file, recovered);
            var id = original.id();
            assertEquals(original, registry.binding(owner, id));
            assertEquals(new ProfileStore.Profile("Atlas", "Copper", texture), recovered.get(id));
            assertEquals("Atlas", registry.displayName(owner, id));
            assertEquals(List.of(id), registry.resolve(owner, "Atlas"));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "Ghost"));
            registry.renameAsync(owner, id, "Next").toCompletableFuture().join();
            assertEquals("Next", registry.displayName(owner, id));
        }
    }

    @Test void intermediateNameStaysReservedWhenASecondEditReturnsToTheOriginalAlias() throws IOException {
        Path file = LocalRegistration.open(root, owner, "MineBot");
        try (var store = ProfileStore.open(root)) {
            var registry = load(file, store);
            var first = registry.resolve(owner, "MineBot").getFirst();
            registry.setLimit(owner, 2).toCompletableFuture().join();
            var second = registry.addLocal(owner).toCompletableFuture().join();
            registry.renameAsync(owner, first, "Atlas").toCompletableFuture().join();
            var beforeRiver = new CountDownLatch(1);
            var beforeAtlas = new CountDownLatch(1);
            try {
                pause(store, beforeRiver);
                var river = registry.renameAsync(owner, first, "River").toCompletableFuture();
                pause(store, beforeAtlas);
                var atlas = registry.renameAsync(owner, first, "Atlas").toCompletableFuture();
                assertEquals(List.of(first), registry.resolve(owner, "Atlas"));
                assertThrows(IllegalArgumentException.class, () -> registry.rename(owner, second, "River"));
                beforeRiver.countDown();
                river.join();
                assertFalse(atlas.isDone());
                assertEquals(List.of(first), registry.resolve(owner, "River"));
                assertThrows(IllegalArgumentException.class, () -> registry.rename(owner, second, "Atlas"));
                beforeAtlas.countDown();
                atlas.join();
                registry.renameAsync(owner, second, "River").toCompletableFuture().join();
                assertEquals(List.of(first, second), registry.resolve(owner, "Atlas,River"));
            } finally {
                beforeRiver.countDown();
                beforeAtlas.countDown();
            }
        }
    }
}
