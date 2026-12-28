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
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

/** File access is worker-only. The world's ProfileStore lock covers these per-body, single-use receipts too. */
final class BodySave {
    private static final String STAMP = "minebot:logout";
    static final String HARDCORE = "minebot:hardcore";
    static final String KEEP_RULE = "minebot:keep_inventory";
    private final Path world;
    private final Binding binding;
    private final Path marker;
    private final Path data;
    private final String identity;
    private final UUID nonce = UUID.randomUUID();
    private String active;
    private boolean paying;
    private boolean paid;

    BodySave(Path world, Binding binding) {
        this.world = world;
        this.binding = binding;
        marker = world.resolve("minebot").resolve(binding.body() + ".state");
        data = world.resolve(WorldApi.directory(LevelResource.PLAYER_DATA_DIR)).resolve(binding.body() + ".dat");
        identity = "v1 " + world.getFileName() + " " + binding.id().value() + " " + binding.body()
                + " " + binding.owner() + " " + binding.name() + " ";
        active = identity + "ACTIVE " + nonce;
    }

    enum Mode { AUTO, MANUAL, HARDCORE }
    record Death(UUID id, Mode mode) {}
    record Admission(String previous, CompoundTag tag, Death death) {
        boolean respawn() { return death != null; }
    }

    UUID nonce() { return nonce; }

    Optional<Death> death() throws IOException {
        return Optional.ofNullable(inspect().death());
    }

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
            return new Admission(null, null, null);
        }
        String receipt = readMarker();
        if (receipt.startsWith(identity + "ACTIVE ") && receipt.contains(" INTENT")) {
            String reason = "Unresolved respawn anchor receipt. Preserve the player save and check minebot/*.state.";
            LoggerFactory.getLogger(BodySave.class).error(reason);
            throw new IOException(reason);
        }
        if (!receipt.startsWith(identity + "LEFT ") && !receipt.startsWith(identity + "DEAD "))
            throw new IOException("Unavailable body");
        byte[] bytes = readData();
        boolean dead = receipt.startsWith(identity + "DEAD ");
        String prefix = identity + (dead ? "DEAD " : "LEFT ");
        String signed = prefix + digest(bytes);
        if (!receipt.startsWith(signed)) throw new IOException("Player data changed");
        CompoundTag tag = decode(bytes);
        var stamp = tag.getStringOr(STAMP, "");
        if (!stamp.startsWith(prefix)) throw new IOException("Logout mismatch");
        var id = BotRegistry.parseUuid(stamp.substring(prefix.length()));
        if (id == null) throw new IOException("Invalid logout id");
        if (!dead) {
            if (!receipt.equals(signed)) throw new IOException("Unexpected logout fields");
            return new Admission(receipt, tag, null);
        }
        Mode initial = initialMode(tag);
        // Only the old writer omitted both the hardcore tag and the v2 extension.
        if (!tag.contains(HARDCORE) && receipt.equals(signed))
            return new Admission(receipt, tag, new Death(id, initial));
        for (Mode mode : Mode.values()) {
            if (initial == Mode.HARDCORE && mode != initial) continue;
            if (receipt.equals(receipt(signed, id, mode)))
                return new Admission(receipt, tag, new Death(id, mode));
        }
        throw new IOException("Invalid death receipt");
    }

    private static String receipt(String signed, UUID id, Mode mode) {
        return signed + " v2 " + id + " " + mode;
    }

    private static Mode initialMode(CompoundTag tag) throws IOException {
        boolean keep = flag(tag, KEEP_RULE);
        if (!keep && !tag.getListOrEmpty("Inventory").isEmpty()) throw new IOException("Death inventory mismatch");
        return tag.contains(HARDCORE) && flag(tag, HARDCORE) ? Mode.HARDCORE : Mode.AUTO;
    }

    private static boolean flag(CompoundTag tag, String field) throws IOException {
        if (ByteTag.ZERO.equals(tag.get(field))) return false;
        if (ByteTag.ONE.equals(tag.get(field))) return true;
        throw new IOException("Invalid death evidence");
    }

    void mode(UUID id, Mode mode) throws IOException {
        var admission = inspect();
        var current = admission.death();
        // An explicit leave can interrupt the placement callback after the new player already exists.
        // A verified LEFT supersedes that death. Never rewrite it as a fresh death.
        if (current == null && admission.previous() != null && mode != Mode.HARDCORE) return;
        if (current == null || !id.equals(current.id()) || current.mode() == Mode.HARDCORE && mode != Mode.HARDCORE)
            throw new IOException("Death changed");
        String previous = admission.previous();
        int length = (identity + "DEAD ").length() + 64;
        write(receipt(previous.substring(0, length), id, mode));
    }

    Admission claim() throws IOException {
        Admission admission = inspect();
        if (admission.respawn() && admission.death().mode() == Mode.HARDCORE)
            throw new IOException("Hardcore death");
        write(active);
        return admission;
    }

    // Persist intent before the only mutating vanilla search. An uncertain ACTIVE receipt
    // cannot be reopened by a new process, even if the underlying player file is intact.
    void anchorIntent(Admission admission, String dimension, long point, int charges) throws IOException {
        requireActive();
        if (!admission.respawn() || paying || charges < 1 || charges > 4)
            throw new IOException("Unexpected anchor claim");
        String intent = active + " v2 " + admission.death().id() + " " + admission.death().mode()
                + " " + dimension + " " + point + " " + charges + " INTENT";
        write(intent);
        active = intent;
        paying = true;
    }

    void anchorPaid() throws IOException {
        requireActive();
        if (!paying || paid) throw new IOException("Unexpected anchor payment");
        paid = true;
        String result = active + " PAID";
        write(result);
        active = result;
    }

    void cancel(Admission admission) throws IOException {
        requireActive();
        if (paid) throw new IOException("Paid anchor cannot be replayed");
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
        String signed = prefix + digest(bytes);
        write(dead ? receipt(signed, nonce, initialMode(expected)) : signed);
    }

    private CompoundTag decode(byte[] bytes) throws IOException {
        var tag = NbtIo.readCompressed(new ByteArrayInputStream(bytes), NbtAccounter.create(16L << 20));
        // Never accept partial codec results as evidence of a clean logout.
        if (!(tag.get("UUID") instanceof IntArrayTag id)
                || UUIDUtil.CODEC.parse(NbtOps.INSTANCE, id).result().filter(binding.body()::equals).isEmpty()
                || tag.getIntOr("DataVersion", -1) != SharedConstants.getCurrentVersion().dataVersion().version()
                || !tag.getStringOr("Dimension", "").matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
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
