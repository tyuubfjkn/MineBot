package dev.minebot.bot;

import dev.minebot.bot.BotRegistry.Binding;
import dev.minebot.bot.BodySave.Death;
import dev.minebot.bot.BodySave.Mode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class RespawnCoordinatorTest {
    @TempDir Path world;
    private final Binding binding = new Binding(new BotId(UUID.randomUUID()), UUID.randomUUID(),
            UUID.randomUUID(), "MB-Scout", new BotRegistry.Camp("minecraft:overworld", 0, 64, 0));
    private final BotId id = binding.id();
    private final Death death = new Death(UUID.randomUUID(), Mode.AUTO);
    private final Map<BotId, CompletableFuture<Void>> pending = new HashMap<>();
    private final List<String> notices = new ArrayList<>();
    private boolean online;
    private boolean available = true;
    private int successfulPlacements;

    private RespawnCoordinator coordinator(RespawnCoordinator.Snapshot snapshot) {
        var access = new RespawnCoordinator.Access(b -> available, b -> true, (owner, bot) -> {
            assertEquals(binding.owner(), owner);
            assertEquals(id, bot);
            online = true;
            successfulPlacements++;
        }, bot -> !online, (b, text) -> notices.add(text), () -> false);
        return new RespawnCoordinator(world, snapshot, Runnable::run, pending, access);
    }

    private RespawnCoordinator empty() {
        return coordinator(new RespawnCoordinator.Snapshot(Map.of()));
    }

    @Test void duplicateCallbackAndDelayedSettlementPlaceOnceOnTheFirstAvailableTick() {
        var coordinator = empty();
        var verified = new CompletableFuture<Void>();
        coordinator.onDeath(binding, death);
        coordinator.onDeath(binding, death);
        coordinator.tick();
        assertEquals(0, successfulPlacements);
        pending.put(id, coordinator.afterRelease(id, verified));
        coordinator.tick();
        assertEquals(0, successfulPlacements);
        verified.complete(null);
        coordinator.tick();
        assertEquals(1, successfulPlacements);
        coordinator.placed(id, "bed");
        online = false;
        coordinator.onDeath(binding, death);
        coordinator.tick();
        assertEquals(1, successfulPlacements);
        assertFalse(coordinator.waiting(id));
    }

    @Test void restartWaitsForTheOriginalOwnerAndNeverCrossesAClosedSession() {
        var snapshot = new RespawnCoordinator.Snapshot(Map.of(binding, death));
        var coordinator = coordinator(snapshot);
        available = false;
        coordinator.tick();
        assertEquals(0, successfulPlacements);
        coordinator.close();
        available = true;
        coordinator.tick();
        assertEquals(0, successfulPlacements);
        var reopened = coordinator(snapshot);
        reopened.tick();
        assertEquals(1, successfulPlacements);
    }

    @Test void failedRemovalIsNeverRetried() {
        var coordinator = empty();
        coordinator.onDeath(binding, death);
        pending.put(id, coordinator.afterRelease(id, CompletableFuture.failedFuture(new IllegalStateException())));
        for (int i = 0; i < 500; i++) coordinator.tick();
        assertEquals(0, successfulPlacements);
        assertFalse(coordinator.waiting(id));
        assertEquals(1, notices.size());
    }

    @Test void temporaryObstructionBacksOffThenRetries() {
        var coordinator = coordinator(new RespawnCoordinator.Snapshot(Map.of(binding, death)));
        coordinator.tick();
        online = false;
        assertTrue(coordinator.failed(id, new RespawnCoordinator.Retry("spawn occupied")));
        for (int i = 0; i < 19; i++) coordinator.tick();
        assertEquals(1, successfulPlacements);
        coordinator.tick();
        assertEquals(2, successfulPlacements);
    }

    @Test void changedTerrainWakesTheClaimBeforeItsFallbackDeadline() {
        var coordinator = coordinator(new RespawnCoordinator.Snapshot(Map.of(binding, death)));
        coordinator.tick();
        online = false;
        var loaded = new java.util.concurrent.atomic.AtomicBoolean();
        coordinator.failed(id, new RespawnCoordinator.Retry("loading spawn chunks", loaded::get));
        coordinator.tick();
        assertEquals(1, successfulPlacements);
        var settlement = new CompletableFuture<Void>();
        pending.put(id, settlement);
        loaded.set(true);
        coordinator.tick();
        assertEquals(1, successfulPlacements, "Terrain readiness bypassed verification");
        settlement.complete(null);
        coordinator.tick();
        assertEquals(2, successfulPlacements, "Ready chunks must wake the waiting admission");
    }

    @Test void firstClaimOwnsItsTurnDuringBackoffAndOwnerReturnWakesIt() {
        var second = new Binding(new BotId(UUID.randomUUID()), binding.owner(), UUID.randomUUID(), "MB-Other",
                binding.camp());
        var attempts = new ArrayList<BotId>();
        var access = new RespawnCoordinator.Access(b -> available, b -> true, (owner, bot) -> attempts.add(bot),
                bot -> true, (b, text) -> notices.add(text), () -> false);
        var coordinator = new RespawnCoordinator(world, new RespawnCoordinator.Snapshot(Map.of()), Runnable::run,
                pending, access);
        coordinator.onDeath(binding, death);
        coordinator.onDeath(second, new Death(UUID.randomUUID(), Mode.AUTO));
        for (var bot : List.of(id, second.id()))
            coordinator.afterRelease(bot, CompletableFuture.completedFuture(null));
        coordinator.tick();
        assertTrue(coordinator.failed(id, new RespawnCoordinator.Retry("spawn occupied")));
        coordinator.tick();
        assertEquals(List.of(id), attempts, "Backoff forfeited first claim");
        available = false;
        coordinator.tick();
        assertTrue(coordinator.status(id).orElseThrow().contains("owner"));
        available = true;
        coordinator.tick();
        assertEquals(List.of(id, id), attempts);
        coordinator.placed(id, "anchor");
        coordinator.tick();
        assertEquals(List.of(id, id, second.id()), attempts);
    }

    @Test void unavailableSaveStaysPausedWhileOwnerIsAwayAndReportsOnceOnReturn() {
        var coordinator = coordinator(new RespawnCoordinator.Snapshot(Map.of(binding, death)));
        coordinator.tick();
        available = online = false;
        coordinator.failed(id, new IllegalStateException("unreadable save"));
        coordinator.tick();
        assertFalse(coordinator.waiting(id));
        assertTrue(notices.isEmpty());
        available = true;
        for (int i = 0; i < 500; i++) coordinator.tick();
        assertEquals(1, successfulPlacements);
        assertEquals(1, notices.size());
    }

    @Test void sharedOwnerAdmissionsCannotCompeteForLastCharge() throws InterruptedException {
        var second = new Binding(new BotId(UUID.randomUUID()), binding.owner(), UUID.randomUUID(), "MB-Other",
                binding.camp());
        var entries = new java.util.LinkedHashMap<Binding, Death>();
        entries.put(binding, death);
        entries.put(second, new Death(UUID.randomUUID(), Mode.AUTO));
        var attempts = new ArrayList<BotId>();
        var firstNotices = new ArrayList<String>();
        var access = new RespawnCoordinator.Access(b -> true, b -> true, (owner, bot) -> attempts.add(bot),
                bot -> !attempts.contains(bot), (b, text) -> (b.equals(second) ? notices : firstNotices).add(text),
                () -> false);
        var coordinator = new RespawnCoordinator(world, new RespawnCoordinator.Snapshot(entries), Runnable::run,
                pending, access);
        var slower = new CompletableFuture<Void>();
        pending.put(id, slower);
        coordinator.tick();
        assertTrue(attempts.isEmpty(), "faster disk must not jump ahead");
        slower.complete(null);
        coordinator.tick();
        coordinator.waitingFor(id, "loading spawn chunks");
        Thread.sleep(1050);
        coordinator.tick();
        coordinator.tick();
        assertEquals(List.of("respawning, loading spawn chunks"), firstNotices);
        coordinator.waitingFor(id, "waiting for safe ground");
        coordinator.tick();
        coordinator.tick();
        assertEquals(List.of("respawning, loading spawn chunks", "respawning, waiting for safe ground"), firstNotices);
        assertEquals(List.of(id), attempts);
        assertEquals(1, notices.size());
        coordinator.placed(id, "anchor");
        coordinator.tick();
        assertEquals(List.of(id, second.id()), attempts);
    }

    @Test void laterManualDeathCannotBypassAnEarlierPendingVerification() {
        var second = new Binding(new BotId(UUID.randomUUID()), binding.owner(), UUID.randomUUID(), "MB-Other",
                binding.camp());
        var entries = new java.util.LinkedHashMap<Binding, Death>();
        entries.put(binding, death);
        entries.put(second, new Death(UUID.randomUUID(), Mode.MANUAL));
        var attempts = new ArrayList<BotId>();
        var access = new RespawnCoordinator.Access(b -> true, b -> true, (owner, bot) -> attempts.add(bot),
                bot -> true, (b, text) -> notices.add(text), () -> false);
        var coordinator = new RespawnCoordinator(world, new RespawnCoordinator.Snapshot(entries),
                Runnable::run, pending, access);
        var verifying = new CompletableFuture<Void>();
        pending.put(id, verifying);
        coordinator.tick();
        assertThrows(IllegalArgumentException.class, () -> coordinator.starting(second),
                "Direct rejoin took a turn without the coordinator's reservation");
        assertTrue(coordinator.request(second));
        coordinator.tick();
        assertTrue(attempts.isEmpty(), "Manual rejoin bypassed verification");
        verifying.complete(null);
        coordinator.tick();
        assertEquals(List.of(id), attempts);
        coordinator.failed(id, new RespawnCoordinator.Retry("Waiting for the landing"));
        coordinator.tick();
        assertEquals(List.of(id), attempts, "Manual rejoin bypassed retry");
        for (int tick = 1; tick < 20; tick++) coordinator.tick();
        assertEquals(List.of(id, id), attempts);
        coordinator.placed(id, "at your respawn anchor");
        coordinator.tick();
        coordinator.tick();
        assertEquals(List.of(id, id, second.id()), attempts);
    }

    @Test void stalePlacementCannotAcknowledgeOrOrphanLeaveBeforeSettlement() {
        var coordinator = coordinator(new RespawnCoordinator.Snapshot(Map.of(binding, death)));
        coordinator.tick();
        var leave = coordinator.cancel(id);
        assertFalse(leave.isDone());
        coordinator.placed(id, "at your respawn anchor"); // delayed completion races explicit leave
        assertTrue(notices.isEmpty(), "Cancelled placement announced success");
        var verification = new CompletableFuture<Void>();
        coordinator.afterRelease(id, verification);
        assertFalse(leave.isDone());
        verification.complete(null);
        assertTrue(leave.isDone(), "Lost the cancellation callback");
        assertFalse(leave.isCompletedExceptionally());
    }

    @Test void stoppingQueuedManualRejoinsKeepsTheAutomaticHeadAndAlreadyAdmittedBodies() {
        var second = new Binding(new BotId(UUID.randomUUID()), binding.owner(), UUID.randomUUID(), "MB-Other",
                binding.camp());
        var entries = new java.util.LinkedHashMap<Binding, Death>();
        entries.put(binding, death);
        entries.put(second, new Death(UUID.randomUUID(), Mode.MANUAL));
        var attempts = new ArrayList<BotId>();
        var access = new RespawnCoordinator.Access(b -> available, b -> true, (owner, bot) -> attempts.add(bot),
                bot -> true, (b, text) -> notices.add(text), () -> false);
        var coordinator = new RespawnCoordinator(world, new RespawnCoordinator.Snapshot(entries),
                Runnable::run, pending, access);
        var verification = new CompletableFuture<Void>();
        pending.put(id, verification);
        coordinator.request(second);
        coordinator.tick();
        assertTrue(attempts.isEmpty());
        coordinator.cancelRequest(second.id());
        assertFalse(coordinator.waiting(second.id()));
        coordinator.request(second);
        coordinator.tick();
        available = false;
        coordinator.cancelRequests(UUID.randomUUID());
        assertTrue(coordinator.waiting(second.id()), "Another owner cancelled the manual summon");
        coordinator.cancelRequests(binding.owner());
        verification.complete(null);
        coordinator.tick();
        available = true;
        coordinator.tick();
        assertEquals(List.of(id), attempts, "Owner return should revive only the automatic head");
        coordinator.placed(id, "at your respawn anchor");
        coordinator.tick();
        assertEquals(List.of(id), attempts, "Cancelled manual admission replayed after the first charge");
        coordinator.request(second);
        coordinator.tick();
        var nonce = coordinator.starting(second);
        coordinator.cancelRequest(second.id());
        coordinator.cancelRequests(binding.owner());
        assertTrue(coordinator.current(second, nonce), "Stop revoked a body already logging in");
        coordinator.placed(second.id(), "at world spawn");
        coordinator.tick();
        assertEquals(List.of(id, second.id()), attempts);
    }

    @Test void explicitLeaveBeforeRemovalCancelsEvenWithADuplicateDeath() {
        var coordinator = empty();
        coordinator.onDeath(binding, death);
        coordinator.cancel(id);
        coordinator.onDeath(binding, death);
        coordinator.tick();
        assertFalse(coordinator.waiting(id));
        assertEquals(0, successfulPlacements);
    }

    @Test void restartDoesNotAutomaticallyReviveManualOrHardcoreDeaths() {
        for (var mode : List.of(Mode.MANUAL, Mode.HARDCORE)) {
            var state = new Death(UUID.randomUUID(), mode);
            var coordinator = coordinator(new RespawnCoordinator.Snapshot(Map.of(binding, state)));
            coordinator.tick();
            assertFalse(coordinator.waiting(id));
            assertEquals(mode == Mode.HARDCORE ? "dead (hardcore mode, revival disabled)" : "offline after death",
                    coordinator.status(id).orElseThrow());
        }
        assertEquals(0, successfulPlacements);
    }
}
