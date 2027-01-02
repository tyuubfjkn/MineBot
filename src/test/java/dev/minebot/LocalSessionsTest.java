package dev.minebot;

import dev.minebot.bot.LocalRegistration;
import dev.minebot.bot.ProfileStore;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.Order;
import dev.minebot.model.ModelClient;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.EnvType;
import net.minecraft.SharedConstants;
import net.minecraft.server.players.NameAndId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LocalSessionsTest {
    @Test void missingProfileDoesNotTurnAnIntegratedWorldIntoADedicatedServer() {
        assertTrue(MineBot.integrated(false, false, EnvType.CLIENT));
        assertTrue(MineBot.integrated(false, true, EnvType.CLIENT));
        assertFalse(MineBot.integrated(true, false, EnvType.SERVER));
        assertFalse(MineBot.integrated(false, false, EnvType.SERVER));
    }

    @Test void originalTransportIsNeverReplacedByASecondMemoryLinkOrAGuest() {
        var first = new Object();
        var second = new Object();
        var owner = new Object();
        var next = new Object();
        var link = new LocalSessions.HostLink<Object, Object>();
        link.capture(second, owner, false, false);
        link.capture(second, owner, true, true);
        assertFalse(link.current(second, owner));
        assertFalse(link.current(null, owner));
        link.capture(first, owner, true, false);
        assertTrue(link.current(first, owner));
        link.capture(second, next, true, false);
        link.capture(first, next, true, false);
        assertFalse(link.current(second, next));
        assertTrue(link.current(first, owner));
        link.replace(second, owner, next);
        link.replace(first, new Object(), next);
        assertTrue(link.current(first, owner));
        link.replace(first, owner, next);
        assertFalse(link.current(first, owner), "a stale leave can retire the new player");
        assertTrue(link.current(first, next));
        link.replace(first, owner, new Object());
        assertTrue(link.current(first, next));
    }

    @Test void onlyTheDefaultNameMayImplicitlyCreateAnIdentity() {
        for (String tail : List.of("status MineBot", "leave MineBot", "join all", "join Ａｌｌ",
                "join MineBot,MineBot", "join 小星", "join One，Two", "join MıneBot"))
            assertFalse(LocalSessions.firstJoin(Order.parse("bot " + tail)), tail);
        assertTrue(LocalSessions.firstJoin(Order.parse("bot join minebot")));
    }

    @Test void refusesAHostNameCollisionBeforeSchedulingRegistration() {
        for (String host : List.of("MineBot", "minebot", "MINEBOT", "MıneBot", "ＭｉｎｅＢｏｔ")) {
            var collision = assertThrows(IllegalArgumentException.class,
                    () -> LocalSessions.checkNewName(Order.parse("bot join MineBot"), host));
            assertTrue(collision.getMessage().contains("player name"));
        }
        assertThrows(IllegalArgumentException.class,
                () -> LocalSessions.checkNewName(Order.parse("bot create Ａｔｌａｓ"), "Atlas"));
        assertDoesNotThrow(() -> LocalSessions.checkNewName(Order.parse("bot status MineBot"), "MineBot"));
        assertDoesNotThrow(() -> LocalSessions.checkNewName(Order.parse("bot join MıneBot"), "MineBot"));
    }

    @Test void requiresExactSessionProfileAndTheOriginalWorldOwnerIfPresent() {
        var owner = new NameAndId(UUID.randomUUID(), "Host");
        var other = new NameAndId(UUID.randomUUID(), "Host");
        assertTrue(LocalSessions.matches(owner, null, owner));
        assertTrue(LocalSessions.matches(owner, owner.id(), owner));
        assertFalse(LocalSessions.matches(owner, other.id(), owner));
        assertFalse(LocalSessions.matches(owner, null, other));
        assertFalse(LocalSessions.matches(owner, owner.id(), new NameAndId(owner.id(), "Guest")));
        assertFalse(LocalSessions.matches(null, owner.id(), owner));
        assertFalse(LocalSessions.matches(owner, owner.id(), null));
    }

    @Test void immediatelyReopenedWorldWaitsForUnlockButAnotherWorldDoesNot(@TempDir Path root) {
        var close = new CompletableFuture<Void>();
        var first = new WorldLease(root.resolve("A"));
        assertTrue(first.ready());
        first.releaseAfter(close);
        var reopened = new WorldLease(root.resolve("A/."));
        assertFalse(reopened.ready());
        var other = new WorldLease(root.resolve("B"));
        assertTrue(other.ready());
        other.releaseAfter(CompletableFuture.completedFuture(null));
        close.complete(null);
        assertTrue(reopened.ready());
        reopened.releaseAfter(CompletableFuture.completedFuture(null));
    }

    @Test void cancelledWaitCannotReleaseAPredecessorsClaim(@TempDir Path world) {
        var closing = new CompletableFuture<Void>();
        new WorldLease(world).releaseAfter(closing);
        var cancelled = new WorldLease(world);
        assertFalse(cancelled.ready());
        cancelled.releaseAfter(CompletableFuture.completedFuture(null));
        var next = new WorldLease(world);
        assertFalse(next.ready());
        closing.complete(null);
        assertTrue(next.ready());
        var unboundPreparation = new CompletableFuture<Void>();
        next.releaseAfter(unboundPreparation);
        var retry = new WorldLease(world);
        assertFalse(retry.ready());
        unboundPreparation.complete(null);
        assertTrue(retry.ready());
        retry.releaseAfter(CompletableFuture.completedFuture(null));
    }

    @Test void latePreparationAfterCancelActuallyUnlocksTheSave(@TempDir Path world) throws Exception {
        SharedConstants.tryDetectVersion();
        Path registration = LocalRegistration.open(world, UUID.randomUUID(), "MineBot");
        var loading = new CompletableFuture<SessionManager.Prepared>();
        var closing = LocalSessions.discard(loading);
        assertFalse(closing.isDone());
        try (var prepared = SessionManager.prepareLocal(registration, world)) {
            assertThrows(IOException.class, () -> ProfileStore.open(world));
            loading.complete(prepared);
            closing.get(5, TimeUnit.SECONDS);
            try (var reopened = ProfileStore.open(world)) {
                assertNotNull(reopened);
            }
        }
    }

    @Test void localModelNeverAcceptsRequests() {
        var owner = UUID.randomUUID();
        try (var model = ModelClient.disabled()) {
            assertFalse(model.allowed(owner));
            assertTrue(model.status(owner).isEmpty());
            var failure = model.submit(owner, UUID.randomUUID(), null)
                    .handle((ignored, error) -> error).toCompletableFuture().join();
            assertEquals(ModelClient.Kind.DISABLED, assertInstanceOf(ModelClient.Failure.class, failure).kind());
        }
    }
}
