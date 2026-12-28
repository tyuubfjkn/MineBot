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
        var unused = new SurvivalRestore(world, binding, CompletableFuture.completedFuture(null), Runnable::run);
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
        var restore = new SurvivalRestore(world, binding, CompletableFuture.completedFuture(null), Runnable::run);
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
