package dev.minebot.bot;

import dev.minebot.compat.WorldApi;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import net.minecraft.SharedConstants;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class BodySaveTest {
    @TempDir Path world;
    private final BotRegistry.Binding binding = new BotRegistry.Binding(new BotId(UUID.randomUUID()),
            UUID.randomUUID(), UUID.randomUUID(), "MB-Scout", new BotRegistry.Camp("minecraft:overworld", 0, 64, 0));
    private Path data;

    @BeforeEach void setup() throws IOException {
        SharedConstants.tryDetectVersion();
        Files.createDirectory(world.resolve("minebot"));
        data = Files.createDirectories(world.resolve(WorldApi.directory(LevelResource.PLAYER_DATA_DIR)))
                .resolve(binding.body() + ".dat");
    }

    private CompoundTag player() {
        var tag = new CompoundTag();
        tag.store("UUID", UUIDUtil.CODEC, binding.body());
        tag.putInt("DataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        tag.putString("Dimension", "minecraft:overworld");
        tag.putInt("playerGameType", 0);
        tag.store("Pos", Vec3.CODEC, new Vec3(3.5, 64, 4.5));
        tag.putFloat("Health", 7);
        tag.putInt("foodLevel", 9);
        tag.put("Inventory", new ListTag());
        return tag;
    }

    private CompoundTag logout() throws IOException {
        var session = new BodySave(world, binding);
        assertNull(session.claim().tag());
        var tag = player();
        session.stamp(tag, false);
        NbtIo.writeCompressed(tag, data);
        session.confirm(tag, false);
        return tag;
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void rejoinPreservesExactlyTheLastPlayableMode(int mode) throws IOException {
        var session = new BodySave(world, binding);
        session.claim();
        var tag = player();
        tag.putInt("playerGameType", mode);
        session.stamp(tag, false);
        NbtIo.writeCompressed(tag, data);
        session.confirm(tag, false);
        assertEquals(tag, new BodySave(world, binding).claim().tag());
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 3, 4, 255})
    void spectatorAndUnknownModesCannotMintLogoutReceipts(int mode) throws IOException {
        var session = new BodySave(world, binding);
        session.claim();
        var tag = player();
        tag.putInt("playerGameType", mode);
        session.stamp(tag, false);
        NbtIo.writeCompressed(tag, data);
        assertThrows(IOException.class, () -> session.confirm(tag, false));
        assertFalse(new BodySave(world, binding).available());
    }

    @ParameterizedTest
    @ValueSource(strings = {"minecraft:the_nether", "minecraft:the_end", "pack:caves/deep"})
    void rejoinUsesTheVerifiedLogoutDimension(String dimension) throws IOException {
        var save = new BodySave(world, binding);
        save.claim();
        var tag = player();
        tag.putString("Dimension", dimension);
        save.stamp(tag, false);
        NbtIo.writeCompressed(tag, data);
        save.confirm(tag, false);
        assertEquals(dimension, new BodySave(world, binding).claim().tag().getStringOr("Dimension", ""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "overworld", "minecraft:OVERWORLD", "invalid dimension", "minecraft:"})
    void invalidDimensionCannotProduceALogoutReceipt(String dimension) throws IOException {
        var save = new BodySave(world, binding);
        save.claim();
        var tag = player();
        tag.putString("Dimension", dimension);
        save.stamp(tag, false);
        NbtIo.writeCompressed(tag, data);
        assertThrows(IOException.class, () -> save.confirm(tag, false));
    }

    @Test void interruptedSessionCannotReopenEvenIfDataIsUnchanged() throws IOException {
        var tag = logout();
        var next = new BodySave(world, binding);
        assertEquals(tag, next.claim().tag());
        assertFalse(new BodySave(world, binding).available());
        // A swallowed save error left yesterday's file and yesterday's receipt.
        assertThrows(IOException.class, () -> next.confirm(tag, false));
        assertFalse(new BodySave(world, binding).available());
    }

    private void death(boolean hardcore, boolean keep) throws IOException {
        var save = new BodySave(world, binding);
        save.claim();
        var tag = player();
        tag.putBoolean("minebot:keep_inventory", keep);
        tag.putBoolean("minebot:hardcore", hardcore);
        save.stamp(tag, true);
        NbtIo.writeCompressed(tag, data);
        save.confirm(tag, true);
    }

    private UUID deathId() throws IOException {
        return new BodySave(world, binding).death().orElseThrow().id();
    }

    @Test void staleDeathCannotReplaceTheCurrentReceiptWithActive() throws IOException {
        death(false, true);
        var expected = deathId();
        var stale = new SurvivalRestore(world, binding, CompletableFuture.completedFuture(null), Runnable::run,
                UUID.randomUUID());
        assertThrows(CompletionException.class, () -> stale.admission().join());
        assertEquals(expected, deathId());
    }

    @Test void interruptionAfterPaymentLocksBeforeAnyNewAdmission() throws IOException {
        death(false, true);
        var id = binding.id();
        var roster = java.util.List.of(binding);
        var pending = new java.util.HashMap<BotId, CompletableFuture<Void>>();
        var admitted = new java.util.concurrent.atomic.AtomicBoolean();
        var access = new RespawnCoordinator.Access(b -> true, b -> true,
                (owner, bot) -> assertFalse(admitted.getAndSet(true), "Replayed debit"),
                bot -> true, (b, text) -> assertFalse(text.contains("respawned")), () -> false);
        var coordinator = new RespawnCoordinator(world, RespawnCoordinator.scan(world, roster),
                Runnable::run, pending, access);
        coordinator.tick();
        var restore = new SurvivalRestore(world, binding, CompletableFuture.completedFuture(null), Runnable::run,
                coordinator.starting(binding));
        restore.anchorIntent("minecraft:the_nether", 35L, 2).join();
        restore.beginPayment();
        restore.anchorPaid().join();
        var leave = coordinator.cancel(id);
        pending.put(id, coordinator.settle(id, restore));
        assertThrows(CompletionException.class, leave::join);
        assertThrows(IllegalArgumentException.class, () -> coordinator.requireAvailable(id));
        assertTrue(coordinator.status(id).orElseThrow().contains("anchor"));
        coordinator.tick();
        assertTrue(RespawnCoordinator.scan(world, roster).faults().get(id).contains("Paid"));
    }

    @Test void hardcoreDeathRetainsRegistrationButCannotRejoinAfterRestart() throws IOException {
        death(true, true);
        var afterRestart = new BodySave(world, binding);
        assertTrue(afterRestart.available());
        assertThrows(IOException.class, afterRestart::claim);
        assertTrue(new BodySave(world, binding).available());
    }

    @Test void deathWithoutKeepInventoryEvidenceCannotAuthorizeRespawn() throws IOException {
        var session = new BodySave(world, binding);
        session.claim();
        var tag = player();
        session.stamp(tag, true);
        NbtIo.writeCompressed(tag, data);
        assertThrows(IOException.class, () -> session.confirm(tag, true));
        assertFalse(new BodySave(world, binding).available());
    }

    @ParameterizedTest
    @ValueSource(strings = {"minebot:hardcore", "minebot:keep_inventory"})
    void malformedDeathEvidenceCannotBeInterpretedAsAnOrdinaryDeath(String field) throws IOException {
        var session = new BodySave(world, binding);
        session.claim();
        var tag = player();
        tag.putBoolean("minebot:keep_inventory", false);
        tag.putBoolean("minebot:hardcore", false);
        tag.putByte(field, (byte) 2);
        session.stamp(tag, true);
        NbtIo.writeCompressed(tag, data);
        assertThrows(IOException.class, () -> session.confirm(tag, true));
    }

    @Test void alteredDeathReceiptCannotBypassHardcoreOrPoseAsLegacy() throws IOException {
        death(true, false);
        var marker = world.resolve("minebot").resolve(binding.body() + ".state");
        var receipt = Files.readString(marker);
        Files.writeString(marker, receipt.replace("HARDCORE", "AUTO"));
        assertFalse(new BodySave(world, binding).available());
        Files.writeString(marker, receipt.substring(0, receipt.indexOf(" v2 ")));
        assertThrows(IOException.class, () -> new BodySave(world, binding).claim());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void interruptedRespawnPreservesTheSingleDeathSnapshot(boolean keep) throws IOException {
        death(false, keep);
        var session = new BodySave(world, binding);
        var admission = session.claim();
        assertTrue(admission.respawn());
        assertEquals(keep, admission.tag().getBoolean("minebot:keep_inventory").orElseThrow());
        assertThrows(IOException.class, () -> new BodySave(world, binding).claim());
        session.cancel(admission);
        assertEquals(admission, new BodySave(world, binding).claim());
    }

    @Test void paidWriteFailureDuringLeaveCannotAcknowledgeOrReplayTheClaim() throws IOException {
        death(false, true);
        var id = binding.id();
        var roster = java.util.List.of(binding);
        var pending = new java.util.HashMap<BotId, CompletableFuture<Void>>();
        var admitted = new java.util.concurrent.atomic.AtomicBoolean();
        var access = new RespawnCoordinator.Access(b -> true, b -> true,
                (owner, bot) -> assertFalse(admitted.getAndSet(true), "Replayed debit"),
                bot -> true, (b, text) -> assertFalse(text.contains("respawned")), () -> false);
        var coordinator = new RespawnCoordinator(world, RespawnCoordinator.scan(world, roster),
                Runnable::run, pending, access);
        coordinator.tick();
        coordinator.starting(binding);
        var work = new java.util.ArrayDeque<Runnable>();
        var restore = new SurvivalRestore(world, binding, CompletableFuture.completedFuture(null), work::add, deathId());
        work.remove().run(); // claim
        var intent = restore.anchorIntent("minecraft:the_nether", 35L, 2);
        assertThrows(IllegalStateException.class, restore::beginPayment);
        work.remove().run();
        intent.join();
        restore.beginPayment();
        restore.anchorPaid(); // the world was debited, the PAID worker is queued
        assertThrows(IllegalStateException.class, restore::beginPayment);
        assertThrows(IllegalStateException.class, restore::anchorPaid);
        var leave = coordinator.cancel(id);
        var settlement = coordinator.settle(id, restore);
        pending.put(id, settlement);
        assertFalse(leave.isDone());
        assertFalse(settlement.isDone());
        var marker = world.resolve("minebot").resolve(binding.body() + ".state");
        var before = Files.readString(marker);
        var original = Files.move(marker, world.resolve("held.state"));
        try {
            work.remove().run(); // force a real requireActive() failure in the PAID worker
        } finally {
            Files.move(original, marker);
        }
        assertInstanceOf(UncheckedIOException.class, assertThrows(CompletionException.class, settlement::join).getCause());
        assertThrows(CompletionException.class, leave::join);
        coordinator.tick();
        var restart = RespawnCoordinator.scan(world, roster);
        assertTrue(restart.faults().containsKey(id));
        assertTrue(restart.deaths().isEmpty());
        assertThrows(BodySave.AnchorLock.class, () -> new BodySave(world, binding).claim());
        assertEquals(before, Files.readString(marker));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void unplacedAnchorCannotBeClearedByAnOtherwiseValidLogout(boolean paid) throws IOException {
        death(false, true);
        var save = new BodySave(world, binding);
        var attempt = save.claim();
        save.anchorIntent(attempt, "minecraft:the_nether", 35L, 2);
        if (paid) save.anchorPaid();
        var tag = player();
        save.stamp(tag, false);
        NbtIo.writeCompressed(tag, data);
        assertThrows(IOException.class, () -> save.confirm(tag, false));
        assertThrows(BodySave.AnchorLock.class, () -> new BodySave(world, binding).claim());
    }

    @Test void laterClaimCannotUseAnotherDeathForIntentOrCancellation() throws IOException {
        death(false, true);
        var first = new BodySave(world, binding);
        var stale = first.claim();
        var tag = stale.tag();
        first.stamp(tag, true);
        NbtIo.writeCompressed(tag, data);
        first.confirm(tag, true);
        var second = new BodySave(world, binding);
        var current = second.claim();
        assertThrows(IOException.class, () -> second.anchorIntent(stale, "minecraft:the_nether", 1L, 1));
        assertThrows(IOException.class, () -> second.cancel(stale));
        second.cancel(current);
        assertEquals(current.death(), new BodySave(world, binding).death().orElseThrow());
    }

    @Test void invalidOrderingEvidenceCannotBeMistakenForLegacyData() throws IOException {
        var session = new BodySave(world, binding);
        session.claim();
        var tag = player();
        tag.putBoolean("minebot:keep_inventory", true);
        tag.putBoolean("minebot:hardcore", false);
        tag.putLong("minebot:death_order", -1);
        session.stamp(tag, true);
        NbtIo.writeCompressed(tag, data);
        assertThrows(IOException.class, () -> session.confirm(tag, true));
    }

    @Test void anchorIntentAndPaidReceiptStayLockedAcrossRestart() throws IOException {
        death(false, true);
        var save = new BodySave(world, binding);
        var admission = save.claim();
        save.anchorIntent(admission, "minecraft:the_nether", 17L, 1);
        var intent = assertThrows(IOException.class, () -> new BodySave(world, binding).claim());
        save.anchorPaid();
        assertThrows(IOException.class, () -> save.cancel(admission));
        var paid = assertThrows(IOException.class, () -> new BodySave(world, binding).claim());
        assertNotEquals(intent.getMessage(), paid.getMessage());
        assertThrows(IOException.class, save::anchorPaid);
    }

    @Test void invalidReceiptOnlyLocksItsOwnActor() throws IOException {
        death(false, true);
        var bad = new BotRegistry.Binding(new BotId(UUID.randomUUID()), binding.owner(), UUID.randomUUID(),
                "MB-Bad", binding.camp());
        Files.writeString(world.resolve("minebot").resolve(bad.body() + ".state"), "damaged");
        var snapshot = RespawnCoordinator.scan(world, java.util.List.of(bad, binding));
        assertEquals(java.util.Set.of(binding), snapshot.deaths().keySet());
        var coordinator = new RespawnCoordinator(world, snapshot, Runnable::run, new java.util.HashMap<>(),
                new RespawnCoordinator.Access(b -> true, b -> true, (owner, id) -> assertEquals(binding.id(), id),
                        id -> true, (b, message) -> {}, () -> false));
        assertThrows(IllegalArgumentException.class, () -> coordinator.requireAvailable(bad.id()));
        assertTrue(coordinator.status(bad.id()).isPresent());
        coordinator.requireAvailable(binding.id());
        coordinator.tick();
    }

    @Test void cancelledAdmissionNeverRepublishesAutoEvenWithNoFollowupWorker() throws IOException {
        death(false, true);
        var pending = new java.util.HashMap<BotId, CompletableFuture<Void>>();
        var access = new RespawnCoordinator.Access(b -> true, b -> true, (owner, id) -> assertEquals(binding.id(), id),
                id -> true, (b, text) -> {}, () -> false);
        var snapshot = RespawnCoordinator.scan(world, java.util.List.of(binding));
        var coordinator = new RespawnCoordinator(world, snapshot, task -> fail("unnecessary follow-up"), pending, access);
        coordinator.tick();
        coordinator.starting(binding);
        var restore = new SurvivalRestore(world, binding, CompletableFuture.completedFuture(null), Runnable::run, deathId());
        var cancelled = coordinator.cancel(binding.id());
        assertFalse(cancelled.isDone());
        coordinator.settle(binding.id(), restore).join();
        cancelled.join();
        assertEquals(BodySave.Mode.MANUAL, new BodySave(world, binding).death().orElseThrow().mode());
    }

    @Test void leaveBeforeDeathPublicationMakesOnlyManualReceiptVisible() throws IOException {
        var save = new BodySave(world, binding);
        save.claim();
        var tag = player();
        tag.putBoolean("minebot:keep_inventory", true);
        tag.putBoolean("minebot:hardcore", false);
        save.stamp(tag, true);
        NbtIo.writeCompressed(tag, data);
        var publication = new BodySave.Publication();
        assertTrue(publication.cancel());
        assertFalse(new BodySave(world, binding).available());
        save.confirm(tag, true, publication);
        var reopened = RespawnCoordinator.scan(world, java.util.List.of(binding));
        assertEquals(BodySave.Mode.MANUAL, reopened.deaths().get(binding).mode());
    }

    @Test void cancellationAfterDispatchStillWinsBeforeReceiptCommit() throws IOException {
        death(false, true);
        var pending = new java.util.HashMap<BotId, CompletableFuture<Void>>();
        var jobs = new java.util.ArrayDeque<Runnable>();
        var snapshot = RespawnCoordinator.scan(world, java.util.List.of(binding));
        var access = new RespawnCoordinator.Access(b -> true, b -> true, (owner, id) -> assertEquals(binding.id(), id),
                id -> true, (b, text) -> {}, () -> false);
        var coordinator = new RespawnCoordinator(world, snapshot, task -> fail("unexpected follow-up"), pending, access);
        coordinator.tick();
        coordinator.starting(binding);
        var restore = new SurvivalRestore(world, binding, CompletableFuture.completedFuture(null), jobs::add, deathId());
        pending.put(binding.id(), coordinator.settle(binding.id(), restore));
        var cancelled = coordinator.cancel(binding.id());
        assertFalse(cancelled.isDone());
        jobs.remove().run();
        cancelled.join();
        assertEquals(BodySave.Mode.MANUAL, new BodySave(world, binding).death().orElseThrow().mode());
    }

    @Test void failureAfterAnAlreadyCommittedAutoReceiptCannotAcknowledgeLeave() throws IOException {
        death(false, true);
        var pending = new java.util.HashMap<BotId, CompletableFuture<Void>>();
        var jobs = new java.util.ArrayDeque<Runnable>();
        var snapshot = RespawnCoordinator.scan(world, java.util.List.of(binding));
        var access = new RespawnCoordinator.Access(b -> true, b -> true, (owner, id) -> fail(),
                id -> true, (b, text) -> {}, () -> false);
        var coordinator = new RespawnCoordinator(world, snapshot, jobs::add, pending, access);
        var cancelled = coordinator.cancel(binding.id());
        assertFalse(cancelled.isDone());
        assertEquals(BodySave.Mode.AUTO, new BodySave(world, binding).death().orElseThrow().mode());
        Files.delete(data);
        jobs.remove().run();
        assertThrows(CompletionException.class, cancelled::join);
        assertFalse(new BodySave(world, binding).available());
    }

    @Test void verifiedUnusedPreviewCanBeCancelledWithoutReplayingAPaidAnchor() throws IOException {
        death(false, false);
        var save = new BodySave(world, binding);
        var admission = save.claim();
        save.anchorIntent(admission, "minecraft:the_nether", 17L, 2);
        save.cancel(admission);
        assertEquals(admission, new BodySave(world, binding).claim());
        assertThrows(IOException.class, save::anchorPaid);
    }

    @Test void explicitLeavePersistsAndAnOldCancellationCannotCancelTheNextDeath() throws IOException {
        death(false, true);
        var save = new BodySave(world, binding);
        var death = save.death().orElseThrow();
        assertEquals(BodySave.Mode.AUTO, death.mode());
        save.mode(death.id(), BodySave.Mode.MANUAL);
        var next = new BodySave(world, binding);
        assertEquals(BodySave.Mode.MANUAL, next.death().orElseThrow().mode());
        var tag = next.claim().tag();
        next.stamp(tag, true);
        NbtIo.writeCompressed(tag, data);
        next.confirm(tag, true);
        assertThrows(IOException.class, () -> save.mode(death.id(), BodySave.Mode.MANUAL));
        assertEquals(BodySave.Mode.AUTO, new BodySave(world, binding).death().orElseThrow().mode());
    }

    @Test void cleanupOfAnUnplacedBodyDoesNotNeedAnotherAdmission() {
        var work = new java.util.ArrayDeque<Runnable>();
        var restore = new SurvivalRestore(world, binding, CompletableFuture.completedFuture(null), work::add, null);
        work.remove().run();
        assertFalse(restore.admission().join());
        var closed = restore.finish();
        assertTrue(work.isEmpty(), "Logout must run independently of the admission queue");
        closed.join();
        assertTrue(new BodySave(world, binding).available());
    }

    @Test void interruptedAnchorPaymentKeepsTheDeathLocked() throws IOException {
        death(false, true);
        var restore = new SurvivalRestore(world, binding, CompletableFuture.completedFuture(null), Runnable::run, deathId());
        restore.anchorIntent("minecraft:the_nether", 35L, 1).join();
        restore.beginPayment();
        assertThrows(CompletionException.class, () -> restore.finish().join());
        assertFalse(new BodySave(world, binding).available());
        var error = assertThrows(IOException.class, () -> new BodySave(world, binding).claim());
        assertTrue(error.getMessage().contains("anchor"));
    }

    @Test void explicitLeaveDuringPlacementDoesNotDamageAnAlreadyVerifiedNormalLogout() throws IOException {
        death(false, true);
        var prior = new BodySave(world, binding);
        var death = prior.death().orElseThrow();
        var session = new BodySave(world, binding);
        session.claim();
        var tag = player();
        session.stamp(tag, false);
        NbtIo.writeCompressed(tag, data);
        session.confirm(tag, false);
        prior.mode(death.id(), BodySave.Mode.MANUAL);
        assertFalse(new BodySave(world, binding).claim().respawn());
    }

    @Test void cannotPayWithoutDurableIntent() throws IOException {
        death(false, true);
        var restore = new SurvivalRestore(world, binding, CompletableFuture.completedFuture(null), Runnable::run, deathId());
        assertThrows(IllegalStateException.class, restore::beginPayment);
        restore.finish().join();
        assertTrue(new BodySave(world, binding).available());
    }

    @Test void explicitLeaveAndThawStayOfflineUntilManualJoinReenablesRecovery() throws IOException {
        death(false, true);
        var roster = java.util.List.of(binding);
        var pending = new java.util.HashMap<BotId, CompletableFuture<Void>>();
        var allowed = new java.util.concurrent.atomic.AtomicBoolean(false);
        var offline = new java.util.concurrent.atomic.AtomicBoolean(true);
        var access = new RespawnCoordinator.Access(b -> true, b -> allowed.get(),
                (owner, id) -> assertTrue(offline.getAndSet(false), "Duplicate join"), id -> offline.get(),
                (b, message) -> {}, () -> false);
        var frozen = new RespawnCoordinator(world, RespawnCoordinator.scan(world, roster), Runnable::run, pending, access);
        frozen.tick();
        pending.get(binding.id()).join();
        frozen.close();
        allowed.set(true);
        var thawed = new RespawnCoordinator(world, RespawnCoordinator.scan(world, roster), Runnable::run, pending, access);
        thawed.tick();
        assertFalse(thawed.waiting(binding.id()));
        assertTrue(offline.get());
        assertTrue(thawed.request(binding));
        thawed.tick();
        assertFalse(offline.get());
        thawed.starting(binding);
        pending.get(binding.id()).join();
        assertEquals(BodySave.Mode.MANUAL, new BodySave(world, binding).death().orElseThrow().mode());
        var retry = new SurvivalRestore(world, binding, pending.get(binding.id()), Runnable::run, deathId());
        thawed.settle(binding.id(), retry).join();
        assertEquals(BodySave.Mode.AUTO, new BodySave(world, binding).death().orElseThrow().mode());
    }

    @Test void legacyDeathIsRecognizedButLeftAndUnregisteredBodiesAreNotScanned() throws IOException {
        var save = new BodySave(world, binding);
        save.claim();
        var tag = player();
        tag.putBoolean("minebot:keep_inventory", true);
        save.stamp(tag, true);
        NbtIo.writeCompressed(tag, data);
        save.confirm(tag, true);
        var marker = world.resolve("minebot").resolve(binding.body() + ".state");
        var receipt = Files.readString(marker);
        Files.writeString(marker, receipt.substring(0, receipt.indexOf(" v2 ")));
        assertTrue(RespawnCoordinator.scan(world, java.util.List.of()).deaths().isEmpty());
        var roster = java.util.List.of(binding);
        var found = RespawnCoordinator.scan(world, roster).deaths().get(binding);
        assertEquals(BodySave.Mode.AUTO, found.mode());
        var next = new BodySave(world, binding);
        var restored = next.claim().tag();
        next.stamp(restored, false);
        NbtIo.writeCompressed(restored, data);
        next.confirm(restored, false);
        assertTrue(RespawnCoordinator.scan(world, roster).deaths().isEmpty());
    }

    @Test void onlyCurrentUnusedClaimCanReleaseTheBody() throws IOException {
        logout();
        var first = new BodySave(world, binding);
        var canceled = first.claim();
        first.cancel(canceled);
        var next = new BodySave(world, binding);
        var current = next.claim();
        assertThrows(IOException.class, () -> first.cancel(canceled));
        assertFalse(new BodySave(world, binding).available());
        next.cancel(current);
        assertTrue(new BodySave(world, binding).available());
    }

    @Test void closingAnUnusedAdmissionAgainCannotReplayItsCancellation() throws IOException {
        var unused = new SurvivalRestore(world, binding, CompletableFuture.completedFuture(null), Runnable::run, null);
        var next = new BodySave(world, binding);
        assertFalse(next.available());
        unused.finish().join();
        assertTrue(next.available());
        next.claim();
        unused.finish().join();
        assertFalse(next.available());
    }

    @Test void alteredFileOrBindingCannotAuthorizeHydration() throws IOException {
        var tag = logout();
        var other = new BotRegistry.Binding(binding.id(), UUID.randomUUID(), binding.body(), binding.name(), binding.camp());
        assertFalse(new BodySave(world, other).available());
        tag.putInt("foodLevel", 10);
        NbtIo.writeCompressed(tag, data);
        assertFalse(new BodySave(world, binding).available());
        Files.delete(data);
        assertFalse(new BodySave(world, binding).available());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void migrationCanRecoverOnlyAFullyVerifiedPreviousOwner(boolean dead) throws IOException {
        if (dead) death(false, true);
        else logout();
        var changed = new BotRegistry.Binding(binding.id(), UUID.randomUUID(), binding.body(),
                binding.name(), binding.camp());
        var previous = new BodySave(world, changed);
        assertFalse(previous.available());
        assertEquals(binding.owner(), previous.previousOwner().orElseThrow());
        assertTrue(new BodySave(world, new BotRegistry.Binding(changed.id(), changed.owner(),
                changed.body(), "MB-Foreign", changed.camp())).previousOwner().isEmpty());
        assertTrue(new BodySave(world, new BotRegistry.Binding(new BotId(UUID.randomUUID()), changed.owner(),
                changed.body(), changed.name(), changed.camp())).previousOwner().isEmpty());
        Files.writeString(data, "invalid player");
        assertTrue(previous.previousOwner().isEmpty());
    }

    @Test void aTrailingUuidWordCannotProduceALogoutReceipt() throws IOException {
        var session = new BodySave(world, binding);
        session.claim();
        var tag = player();
        int[] words = UUIDUtil.uuidToIntArray(binding.body());
        tag.putIntArray("UUID", new int[]{words[0], words[1], words[2], words[3], 1});
        session.stamp(tag, false);
        NbtIo.writeCompressed(tag, data);
        assertThrows(IOException.class, () -> session.confirm(tag, false));
        assertFalse(new BodySave(world, binding).available());
    }

    @ParameterizedTest
    @ValueSource(strings = {"extra", "short", "missing", "wrong type", "infinite", "NaN"})
    void malformedPositionCannotProduceALogoutReceipt(String kind) throws IOException {
        var session = new BodySave(world, binding);
        session.claim();
        var tag = player();
        var pos = tag.getList("Pos").orElseThrow();
        switch (kind) {
            case "extra" -> pos.add(DoubleTag.valueOf(1));
            case "short" -> pos.remove(2);
            case "missing" -> tag.remove("Pos");
            case "wrong type" -> tag.putString("Pos", "3.5 64 4.5");
            case "infinite" -> pos.set(0, DoubleTag.valueOf(Double.POSITIVE_INFINITY));
            case "NaN" -> pos.set(1, DoubleTag.valueOf(Double.NaN));
            default -> fail(kind);
        }
        session.stamp(tag, false);
        NbtIo.writeCompressed(tag, data);
        assertThrows(IOException.class, () -> session.confirm(tag, false));
        assertFalse(new BodySave(world, binding).available());
    }

    @Test void matchingOldReceiptCannotAdmitAFourthCoordinateForRestore() throws Exception {
        var tag = logout();
        tag.getList("Pos").orElseThrow().add(DoubleTag.valueOf(1));
        NbtIo.writeCompressed(tag, data);
        // Simulate an older writer that accepted four coordinates and signed off those exact bytes.
        var state = world.resolve("minebot").resolve(binding.body() + ".state");
        String receipt = Files.readString(state);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(data));
        String old = receipt.substring(0, receipt.lastIndexOf(' ') + 1) + HexFormat.of().formatHex(digest);
        Files.writeString(state, old);
        var restore = new SurvivalRestore(world, binding, CompletableFuture.completedFuture(null), Runnable::run, null);
        var failure = assertThrows(CompletionException.class, () -> restore.admission().join());
        assertInstanceOf(UncheckedIOException.class, failure.getCause());
        assertEquals(old, Files.readString(state));
    }

    @Test void saveAllAndPartialOrForeignLogoutAreNotClean() throws IOException {
        var session = new BodySave(world, binding);
        session.claim();
        var expected = player();
        NbtIo.writeCompressed(expected, data);
        session.stamp(expected, false);
        assertThrows(IOException.class, () -> session.confirm(expected, false));
        expected.remove("Inventory");
        NbtIo.writeCompressed(expected, data);
        assertThrows(IOException.class, () -> session.confirm(expected, false));
        var wrong = player();
        wrong.store("UUID", UUIDUtil.CODEC, UUID.randomUUID());
        session.stamp(wrong, true);
        NbtIo.writeCompressed(wrong, data);
        assertThrows(IOException.class, () -> session.confirm(wrong, true));
        assertFalse(new BodySave(world, binding).available());
    }
}
