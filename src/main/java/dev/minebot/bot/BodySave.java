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
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.SharedConstants;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

/** File access is worker-only. The world's ProfileStore lock covers these per-body, single-use receipts too. */
final class BodySave {
    private static final String STAMP = "minebot:logout";
    static final String HARDCORE = "minebot:hardcore";
    static final String KEEP_RULE = "minebot:keep_inventory";
    static final String DEATH_ORDER = "minebot:death_order";
    private final Path world;
    private final Binding binding;
    private final Path marker;
    private final Path data;
    private final String ownerPrefix;
    private final String identity;
    private final UUID nonce = UUID.randomUUID();
    private String active;
    private Admission claimed;
    private boolean paying;
    private boolean paymentAttempted;
    private boolean paid;

    BodySave(Path world, Binding binding) {
        this.world = world;
        this.binding = binding;
        marker = world.resolve("minebot").resolve(binding.body() + ".state");
        data = world.resolve(WorldApi.directory(LevelResource.PLAYER_DATA_DIR)).resolve(binding.body() + ".dat");
        ownerPrefix = "v1 " + world.getFileName() + " " + binding.id().value() + " " + binding.body() + " ";
        identity = ownerPrefix + binding.owner() + " " + binding.name() + " ";
        active = identity + "ACTIVE " + nonce;
    }

    enum Mode { AUTO, MANUAL, HARDCORE }

    static final class AnchorLock extends IOException {
        AnchorLock(boolean paid) {
            super((paid ? "Paid respawn anchor, incomplete placement." : "Unresolved respawn anchor receipt.")
                    + " Preserve the player save and check minebot/*.state.");
        }
    }

    /** Last chance to cancel an automatic publication without waiting for worker IO on the world thread. */
    static final class Publication {
        private final AtomicReference<Mode> choice = new AtomicReference<>();
        boolean cancel() { return choice.compareAndSet(null, Mode.MANUAL); }
        boolean automatic() { return choice.compareAndSet(null, Mode.AUTO); }
    }
    // Order zero is reserved for old receipts. New ordinals are covered by the existing player-file digest.
    record Death(UUID id, Mode mode, long order) {
        Death(UUID id, Mode mode) { this(id, mode, 0); }
    }
    record Admission(String previous, CompoundTag tag, Death death) {
        boolean respawn() { return death != null; }
    }

    UUID nonce() { return nonce; }

    Optional<Death> death() throws IOException {
        return Optional.ofNullable(inspect().death());
    }

    /** Migration evidence only. Never authorize the current claimant through an old owner's receipt. */
    Optional<UUID> previousOwner() {
        try {
            String receipt = readMarker();
            int at = ownerPrefix.length();
            if (!receipt.startsWith(ownerPrefix) || !receipt.startsWith(" " + binding.name() + " ", at + 36))
                return Optional.empty();
            var owner = BotRegistry.parseUuid(receipt.substring(at, at + 36));
            if (owner == null) return Optional.empty();
            var previous = new Binding(binding.id(), owner, binding.body(), binding.name(), binding.camp(),
                    binding.defaultName());
            var verified = new BodySave(world, previous).inspect();
            return receipt.equals(verified.previous()) ? Optional.of(owner) : Optional.empty();
        } catch (IOException | RuntimeException invalid) {
            return Optional.empty();
        }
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
            var lock = new AnchorLock(receipt.endsWith(" INTENT PAID"));
            LoggerFactory.getLogger(BodySave.class).error(lock.getMessage());
            throw lock;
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
                return new Admission(receipt, tag, new Death(id, mode, tag.getLongOr(DEATH_ORDER, 0)));
        }
        throw new IOException("Invalid death receipt");
    }

    private static String receipt(String signed, UUID id, Mode mode) {
        return signed + " v2 " + id + " " + mode;
    }

    private static Mode initialMode(CompoundTag tag) throws IOException {
        if (tag.contains(DEATH_ORDER) && (!(tag.get(DEATH_ORDER) instanceof LongTag)
                || tag.getLongOr(DEATH_ORDER, 0) <= 0 || !tag.contains(HARDCORE)))
            throw new IOException("Invalid death order");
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
        return claim(inspect());
    }

    Admission claimExpected(UUID expectedDeath) throws IOException {
        var admission = inspect();
        if (!java.util.Objects.equals(expectedDeath, admission.respawn() ? admission.death().id() : null))
            throw new IOException("Death changed");
        return claim(admission);
    }

    private Admission claim(Admission admission) throws IOException {
        if (claimed != null) throw new IOException("Claim already used");
        if (admission.respawn() && admission.death().mode() == Mode.HARDCORE)
            throw new IOException("Hardcore death");
        write(active);
        claimed = admission;
        return admission;
    }

    void placed(Admission admission) {
        if (claimed != admission) throw new IllegalStateException("Claim changed");
        claimed = null; // Release the player's NBT. This admission can no longer be cancelled as unused.
    }

    // Persist intent before the only mutating vanilla search. An uncertain ACTIVE receipt
    // cannot be reopened by a new process, even if the underlying player file is intact.
    void anchorIntent(Admission admission, String dimension, long point, int charges) throws IOException {
        requireActive();
        if (claimed != admission || !admission.respawn() || paying || charges < 1 || charges > 4)
            throw new IOException("Unexpected anchor claim");
        String intent = active + " v2 " + admission.death().id() + " " + admission.death().mode()
                + " " + dimension + " " + point + " " + charges + " INTENT";
        write(intent);
        active = intent;
        paying = true;
    }

    void anchorPaid() throws IOException {
        if (!paying || paymentAttempted) throw new IOException("Unexpected anchor payment");
        paymentAttempted = true;
        requireActive();
        String result = active + " PAID";
        write(result);
        active = result;
        paid = true;
    }

    void cancel(Admission admission) throws IOException {
        cancel(admission, null);
    }

    void cancel(Admission admission, Publication publication) throws IOException {
        requireActive();
        if (claimed != admission || paymentAttempted) throw new IOException("Claim cannot be replayed");
        if (admission.previous() == null) {
            synchronized (StagedMarker.class) { Files.delete(marker); }
        }
        else if (admission.respawn() && publication != null)
            publish(admission.previous().substring(0, (identity + "DEAD ").length() + 64),
                    admission.death().id(), publication);
        else write(admission.previous());
    }

    // A save-all file (even with identical gameplay values) cannot prove a logout.
    void stamp(CompoundTag tag, boolean dead) {
        tag.putString(STAMP, identity + (dead ? "DEAD " : "LEFT ") + nonce);
    }

    void confirm(CompoundTag expected, boolean dead) throws IOException {
        confirm(expected, dead, null);
    }

    void confirm(CompoundTag expected, boolean dead, Publication publication) throws IOException {
        if (paying && (!paid || claimed != null)) throw new IOException("Unconfirmed anchor placement");
        String prefix = identity + (dead ? "DEAD " : "LEFT ");
        if (!expected.getStringOr(STAMP, "").equals(prefix + nonce))
            throw new IOException("Stale logout");
        byte[] bytes = readData();
        if (!decode(bytes).equals(expected)) throw new IOException("Incomplete player save");
        requireActive();
        String signed = prefix + digest(bytes);
        if (!dead) write(signed);
        else if (initialMode(expected) == Mode.HARDCORE) write(receipt(signed, nonce, Mode.HARDCORE));
        else publish(signed, nonce, publication);
    }

    private void publish(String signed, UUID id, Publication publication) throws IOException {
        write(receipt(signed, id, Mode.AUTO), publication, receipt(signed, id, Mode.MANUAL));
    }

    private CompoundTag decode(byte[] bytes) throws IOException {
        var tag = NbtIo.readCompressed(new ByteArrayInputStream(bytes), NbtAccounter.create(16L << 20));
        // Never accept partial codec results as evidence of a clean logout.
        if (!(tag.get("UUID") instanceof IntArrayTag id)
                || UUIDUtil.CODEC.parse(NbtOps.INSTANCE, id).result().filter(binding.body()::equals).isEmpty()
                || tag.getIntOr("DataVersion", -1) != SharedConstants.getCurrentVersion().dataVersion().version()
                || !tag.getStringOr("Dimension", "").matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
                || !(tag.get("playerGameType") instanceof IntTag)
                || !CompanionModes.playableId(tag.getIntOr("playerGameType", -1))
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
        write(text, null, null);
    }

    private void write(String text, Publication publication, String manual) throws IOException {
        try (var staged = new StagedMarker()) {
            stage(staged.temp, text);
            if (!staged.publish(publication)) {
                stage(staged.temp, manual);
                staged.publish(null);
            }
        }
    }

    /** Only workers take this monitor. Directory scans must see a stable set of names,
     * but slow writes and fsyncs can proceed in parallel with registration. */
    final class StagedMarker implements AutoCloseable {
        private static final Map<Path, String> writing = new HashMap<>();
        private final Path temp;

        StagedMarker() throws IOException {
            synchronized (StagedMarker.class) {
                temp = Files.createTempFile(marker.getParent(), "body-", ".tmp").toAbsolutePath().normalize();
                writing.put(temp, marker.getFileName().toString());
            }
        }

        static String destination(Path path) {
            assert Thread.holdsLock(StagedMarker.class);
            return writing.get(path.toAbsolutePath().normalize());
        }

        private boolean publish(Publication publication) throws IOException {
            synchronized (StagedMarker.class) {
                // A racing leave wins right up to the move, including while a directory scan completes.
                if (publication != null && !publication.automatic()) return false;
                Files.move(temp, marker, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                writing.remove(temp);
                return true;
            }
        }

        @Override public void close() throws IOException {
            synchronized (StagedMarker.class) {
                if (writing.remove(temp) != null) Files.deleteIfExists(temp);
            }
        }
    }

    private static void stage(Path file, String text) throws IOException {
        try (var channel = FileChannel.open(file, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            var buffer = ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
            while (buffer.hasRemaining()) channel.write(buffer);
            channel.force(true);
        }
    }
}
