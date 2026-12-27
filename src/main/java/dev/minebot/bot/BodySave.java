package dev.minebot.bot;

import dev.minebot.bot.BotRegistry.Binding;
import dev.minebot.compat.WorldApi;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

/** File access is worker-only. The world's ProfileStore lock covers these per-body, single-use receipts too. */
final class BodySave {
    private static final String STAMP = "minebot:logout";
    private final Path world;
    private final Binding binding;
    private final Path marker;
    private final Path data;
    private final String identity;
    private final UUID nonce = UUID.randomUUID();
    private final String active;

    BodySave(Path world, Binding binding) {
        this.world = world;
        this.binding = binding;
        marker = world.resolve("minebot").resolve(binding.body() + ".state");
        data = world.resolve(WorldApi.directory(LevelResource.PLAYER_DATA_DIR)).resolve(binding.body() + ".dat");
        identity = "v1 " + world.getFileName() + " " + binding.id().value() + " " + binding.body()
                + " " + binding.owner() + " " + binding.name() + " ";
        active = identity + "ACTIVE " + nonce;
    }

    record Admission(String previous, CompoundTag tag, boolean respawn) {}

    boolean available() {
        try {
            inspect();
            return true;
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }

    private Admission inspect() throws IOException {
        if (Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) {
            if (!BodyIdentity.unused(world, binding)) throw new IOException("Unclaimed player data");
            return new Admission(null, null, false);
        }
        String receipt = readMarker();
        if (!receipt.startsWith(identity + "LEFT ") && !receipt.startsWith(identity + "DEAD "))
            throw new IOException("Unavailable body");
        byte[] bytes = readData();
        boolean dead = receipt.startsWith(identity + "DEAD ");
        String prefix = identity + (dead ? "DEAD " : "LEFT ");
        if (!receipt.equals(prefix + digest(bytes)))
            throw new IOException("Player data changed");
        CompoundTag tag = decode(bytes);
        if (!tag.getStringOr(STAMP, "").startsWith(prefix))
            throw new IOException("Logout mismatch");
        return new Admission(receipt, tag, dead);
    }

    Admission claim() throws IOException {
        Admission admission = inspect();
        write(active);
        return admission;
    }

    void cancel(Admission admission) throws IOException {
        requireActive();
        if (admission.previous() == null) Files.delete(marker);
        else write(admission.previous());
    }

    // A save-all file (even with identical gameplay values) cannot prove a logout.
    void stamp(CompoundTag tag, boolean dead) {
        tag.putString(STAMP, identity + (dead ? "DEAD " : "LEFT ") + nonce);
    }

    void confirm(CompoundTag expected, boolean dead) throws IOException {
        String prefix = identity + (dead ? "DEAD " : "LEFT ");
        if (!expected.getStringOr(STAMP, "").equals(prefix + nonce))
            throw new IOException("Stale logout");
        byte[] bytes = readData();
        if (!decode(bytes).equals(expected)) throw new IOException("Incomplete player save");
        requireActive();
        write(prefix + digest(bytes));
    }

    private CompoundTag decode(byte[] bytes) throws IOException {
        var tag = NbtIo.readCompressed(new ByteArrayInputStream(bytes), NbtAccounter.create(16L << 20));
        // Never accept partial codec results as evidence of a clean logout.
        if (!(tag.get("UUID") instanceof IntArrayTag id)
                || UUIDUtil.CODEC.parse(NbtOps.INSTANCE, id).result().filter(binding.body()::equals).isEmpty()
                || tag.getIntOr("DataVersion", -1) != SharedConstants.getCurrentVersion().dataVersion().version()
                || !tag.getStringOr("Dimension", "").equals("minecraft:overworld")
                || tag.getIntOr("playerGameType", -1) != GameType.SURVIVAL.getId()
                || position(tag).isEmpty() || tag.getList("Inventory").isEmpty()
                || !(tag.getFloatOr("Health", 0) > 0) || tag.getIntOr("foodLevel", -1) < 0
                || tag.contains("RootVehicle") || !tag.getListOrEmpty("ender_pearls").isEmpty())
            throw new IOException("Unsupported player data");
        return tag;
    }

    static Optional<Vec3> position(CompoundTag tag) {
        return tag.getList("Pos").filter(pos -> pos.size() == 3)
                .flatMap(pos -> Vec3.CODEC.parse(NbtOps.INSTANCE, pos).result())
                .filter(Vec3::isFinite);
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private byte[] readData() throws IOException {
        if (!Files.isRegularFile(data, LinkOption.NOFOLLOW_LINKS) || Files.size(data) > 16L << 20)
            throw new IOException("Invalid player data file");
        return Files.readAllBytes(data);
    }

    private String readMarker() throws IOException {
        if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) || Files.size(marker) > 2048)
            throw new IOException("Invalid body state file");
        return Files.readString(marker);
    }

    private void requireActive() throws IOException {
        if (!active.equals(readMarker())) throw new IOException("Claim changed");
    }

    private void write(String text) throws IOException {
        Path temp = Files.createTempFile(marker.getParent(), "body-", ".tmp");
        try {
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                var buffer = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            Files.move(temp, marker, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
