package dev.minebot.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.minebot.bot.BotRegistry.Binding;
import dev.minebot.protocol.StrictJson;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.slf4j.LoggerFactory;
import static java.nio.file.StandardOpenOption.*;

/** Per-save display metadata. Only vanilla owns the contents of a player's body. */
public final class ProfileStore implements AutoCloseable {
    /** Untrusted on disk. SkinService verifies this against the current catalogue and authlib. */
    public record Texture(UUID source, String value, String signature) {}
    public record Profile(String alias, String skin, Texture texture) {
        public Profile(String alias, String skin) { this(alias, skin, null); }
    }
    private static final Profile DEFAULT = new Profile(null, null);
    private final Map<BotId, Profile> current = new HashMap<>();
    // Only the atomic replacement publishes current. Edits compose against the queue instead.
    private final Map<BotId, Profile> queued = new HashMap<>();
    // Count every queued and committed claim, including A -> B -> A and skin-only writes.
    private final Map<String, Map<BotId, Integer>> aliases = new HashMap<>();
    private final Set<BotId> quarantined = new HashSet<>();
    private final Path file;
    private final FileChannel lock;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("minebot-profile-writer").factory());
    // Only the writer mutates this document after startup. Keep quarantined records for operator repair.
    private final JsonArray rows;
    private final Map<BotId, Integer> positions = new HashMap<>();
    private CompletableFuture<Void> tail = CompletableFuture.completedFuture(null);
    private final Map<BotId, CompletionStage<Void>> receipts = new HashMap<>();
    private volatile CompletionException writeFailure;
    private boolean tickBound;
    private boolean routingFailed;
    private boolean closed;
    private UUID host;
    private OwnerLimits local;
    private boolean adding;

    /** Blocking startup IO. One active writer is allowed per save directory across processes. */
    public static ProfileStore open(Path worldRoot) throws IOException {
        Path directory = Files.createDirectories(worldRoot.resolve("minebot"));
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid world directory");
        var lock = FileChannel.open(directory.resolve("profiles.lock"), CREATE, WRITE, LinkOption.NOFOLLOW_LINKS);
        try {
            if (lock.tryLock() == null) throw new IOException("World profiles already open");
            Path file = directory.resolve("profiles.json");
            if (Files.isSymbolicLink(file)) throw new IOException("Invalid world profiles");
            JsonArray rows;
            try {
                rows = readRows(file, "profiles");
            } catch (NoSuchFileException absent) {
                rows = new JsonArray();
            }
            return new ProfileStore(file, lock, rows);
        } catch (IOException | RuntimeException ex) {
            lock.close();
            if (ex instanceof OverlappingFileLockException) throw new IOException("World profiles already open", ex);
            throw ex;
        }
    }

    private ProfileStore(Path file, FileChannel lock, JsonArray rows) throws IOException {
        this.file = file;
        this.lock = lock;
        this.rows = rows;
        for (int index = 0; index < rows.size(); index++) {
            var value = rows.get(index);
            if (!value.isJsonObject()) throw new IOException("Unidentifiable profile record");
            JsonObject row = value.getAsJsonObject();
            UUID uuid = BotRegistry.parseUuid(BotRegistry.string(row, "id"));
            if (uuid == null) throw new IOException("Unidentifiable profile ID");
            var id = new BotId(uuid);
            if (positions.putIfAbsent(id, index) != null) quarantined.add(id);
            try {
                String name = optionalString(row, "alias");
                String alias = name == null ? null : BotRegistry.alias(name);
                // A corrupt skin cannot release a recognizable name to a different companion.
                indexAlias(id, alias);
                current.put(id, appearance(row, alias));
            } catch (IllegalArgumentException invalid) {
                quarantined.add(id);
            }
        }
    }

    private static Profile appearance(JsonObject row, String alias) {
        String skin = BotRegistry.string(row, "skin");
        if (skin == null || skin.isBlank()) return new Profile(alias, null);
        if (row.get("texture") instanceof JsonObject cached) {
            var source = BotRegistry.parseUuid(BotRegistry.string(cached, "source"));
            String value = BotRegistry.string(cached, "value");
            String signature = BotRegistry.string(cached, "signature");
            if (source != null && value != null && signature != null)
                return new Profile(alias, skin, new Texture(source, value, signature));
        }
        return new Profile(alias, skin);
    }

    static Profile localProfile(JsonObject row) {
        String alias = optionalString(row, "alias");
        return appearance(row, alias == null ? null : BotRegistry.alias(alias));
    }

    Path world() { return file.toAbsolutePath().normalize().getParent().getParent(); }

    synchronized void bindLocal(Path config, UUID owner, OwnerLimits limits, Map<BotId, Profile> expected) throws IOException {
        if (!config.equals(file.toAbsolutePath().normalize().resolveSibling(LocalRegistration.FILE))
                || closed || local != null || !quarantined.isEmpty() || !current.equals(expected))
            throw new IOException("Local profiles do not match this world");
        host = owner;
        local = limits;
    }

    @FunctionalInterface
    interface Change { void write() throws IOException; }

    /** Both permissions and registration commits share the profile writer and shutdown barrier. */
    synchronized CompletionStage<Void> membership(boolean append, Change change) {
        if (closed || failed() || append && adding) throw new IllegalArgumentException("Cannot change registration");
        if (append) adding = true;
        var commit = tail.thenRunAsync(() -> {
            synchronized (this) {
                if (closed) throw new IllegalStateException("World profiles closed");
            }
            try {
                change.write();
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }, writer).whenComplete((ok, error) -> {
            if (append) synchronized (this) { adding = false; }
        });
        // Rejecting an append must not disable the original companion. Preserve any pre-existing
        // failed profile write, and make close() drain this attempt before releasing the lock.
        tail = commit.handle((ok, error) -> {
            if (writeFailed()) throw writeFailure;
            return null;
        });
        // A synchronous continuation may enqueue another save and immediately close the store.
        // Publish only after the drain marker completes, off the writer that must run that save.
        return tail.thenComposeAsync(ignored -> commit).minimalCompletionStage();
    }

    synchronized boolean writable() { return !closed && !failed(); }

    /** Only the writer sees the exact disk generation. Later in-memory edits may already be queued. */
    void commitLocal(OwnerLimits after, BooleanSupplier authorized) throws IOException {
        var before = local;
        LocalRegistration.commit(world(), host, before, after, rows, authorized);
        synchronized (this) {
            if (after.registrations().size() > before.registrations().size()) {
                BotId id = after.registrations().getLast().id();
                positions.put(id, rows.size());
                rows.add(row(id, DEFAULT));
                current.put(id, DEFAULT);
            }
            local = after;
        }
    }

    static JsonArray readRows(Path file, String field) throws IOException {
        if (readObject(file).get(field) instanceof JsonArray array) return array;
        throw new IOException("Expected a " + field + " array");
    }

    /** Strict startup configuration. Duplicate members are ambiguous even inside a deny list. */
    public static JsonObject readObject(Path file) throws IOException {
        return readObject(Files.newBufferedReader(file));
    }

    /** Consumes and closes a strict JSON source, rejecting duplicate keys at any depth. */
    public static JsonObject readObject(java.io.Reader source) throws IOException {
        return StrictJson.readObject(source);
    }

    private static String optionalString(JsonObject row, String field) {
        if (!row.has(field) || row.get(field).isJsonNull()) return null;
        String value = BotRegistry.string(row, field);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Invalid " + field);
        return value;
    }

    private void indexAlias(BotId id, String alias) {
        if (alias != null)
            aliases.computeIfAbsent(BotRegistry.key(alias), ignored -> new HashMap<>()).merge(id, 1, Integer::sum);
    }

    synchronized boolean aliasAvailable(BotId id, String name) {
        var ids = aliases.get(BotRegistry.key(name));
        return ids == null || ids.size() == 1 && ids.containsKey(id);
    }

    /** Bind at session activation and publish writer failure once per START_SERVER_TICK. The failed
     * receipt is immediate, but a worker cannot revoke the second lookup in a server callback. */
    synchronized void beginTick() {
        tickBound = true;
        routingFailed = failed();
    }

    private boolean failed() {
        return writeFailed() || tail.isCompletedExceptionally();
    }

    synchronized boolean disabled(BotId id) {
        return closed || (tickBound ? routingFailed : failed()) || quarantined.contains(id);
    }

    public boolean writeFailed() { return writeFailure != null; }

    boolean reportedWriteFailure(RuntimeException failure) { return failure == writeFailure; }

    public synchronized Profile get(BotId id) {
        if (disabled(id)) throw new IllegalArgumentException("Companion profile unavailable");
        var committed = current.getOrDefault(id, DEFAULT);
        var edit = queued.get(id);
        // SkinService must see a queued reset immediately to revoke a pending signed texture.
        return edit == null ? committed : new Profile(committed.alias(), edit.skin(), edit.texture());
    }

    synchronized Profile forEdit(BotId id) {
        return queued.getOrDefault(id, get(id));
    }

    /** A write can commit just before a later failure, without a display tick in between. */
    synchronized String retiringName(Binding binding) {
        if (!writeFailed() || quarantined.contains(binding.id()))
            throw new IllegalArgumentException("Companion profile unavailable");
        var alias = current.getOrDefault(binding.id(), DEFAULT).alias();
        return alias == null ? binding.defaultName() : alias;
    }

    /** Queue an already authorized appearance change. Command paths must authorize through BotRegistry. */
    public synchronized void save(BotId id, String alias, String skin) {
        saveAsync(id, alias, skin);
    }

    synchronized CompletionStage<Void> saveAsync(BotId id, String alias, String skin) {
        var old = forEdit(id);
        return save(id, alias, skin, Objects.equals(skin, old.skin()) ? old.texture() : null);
    }

    /** Commit a selection and its original signed property together, keeping the latest nickname. */
    public synchronized void saveTexture(BotId id, String skin, Texture texture) {
        saveTextureAsync(id, skin, texture);
    }

    public synchronized CompletionStage<Void> saveTextureAsync(BotId id, String skin, Texture texture) {
        if ((skin == null) != (texture == null)) throw new IllegalArgumentException("Incomplete texture");
        return save(id, forEdit(id).alias(), skin, texture);
    }

    private CompletionStage<Void> save(BotId id, String alias, String skin, Texture texture) {
        if (adding) throw new IllegalArgumentException("Registration in progress");
        if (failed()) throw new IllegalArgumentException("Companion profiles are disabled. Contact the server owner.");
        Objects.requireNonNull(id.value());
        if (id.value().equals(new UUID(0, 0))) throw new IllegalArgumentException("Invalid companion ID");
        Profile old = forEdit(id);
        if (skin != null && (skin.isBlank()
                || skin.codePoints().anyMatch(c -> Character.getType(c) == Character.SURROGATE)))
            throw new IllegalArgumentException("Invalid skin");
        var next = new Profile(alias == null ? null : BotRegistry.alias(alias), skin, texture);
        if (local != null) {
            var proposed = new HashMap<>(current);
            proposed.putAll(queued);
            proposed.put(id, next);
            LocalRegistration.checkProfiles(local.registrations(), proposed);
        }
        // The in-memory value can precede its atomic move. Never borrow a different bot's receipt.
        if (next.equals(old)) return receipts.getOrDefault(id, CompletableFuture.completedStage(null));
        if (next.alias() != null && !aliasAvailable(id, next.alias()))
            throw new IllegalArgumentException("Alias in use");
        queued.put(id, next);
        indexAlias(id, next.alias());
        tail = tail.thenRunAsync(() -> {
            try {
                persist(id, next);
                publish(id, next);
            } catch (IOException | RuntimeException ex) {
                // A failed tail prevents subsequent persists, so this reports only the first failure.
                var failure = new CompletionException(ex instanceof IOException io
                        ? new UncheckedIOException("Could not replace world profiles", io) : ex);
                writeFailure = failure;
                LoggerFactory.getLogger(ProfileStore.class).error(
                        "MineBot profile save failed. Profiles disabled. Check world storage and permissions.");
                throw failure;
            }
        }, writer);
        var receipt = tail.minimalCompletionStage();
        receipts.put(id, receipt);
        return receipt;
    }

    private synchronized void publish(BotId id, Profile next) {
        Profile previous = current.put(id, next);
        if (queued.get(id) == next) queued.remove(id);
        if (previous != null && previous.alias() != null) {
            String key = BotRegistry.key(previous.alias());
            var claims = aliases.get(key);
            claims.compute(id, (ignored, count) -> count == 1 ? null : count - 1);
            if (claims.isEmpty()) aliases.remove(key);
        }
    }

    static JsonObject row(BotId id, Profile next) {
        var row = new JsonObject();
        row.addProperty("id", id.value().toString());
        row.addProperty("alias", next.alias());
        row.addProperty("skin", next.skin());
        if (next.texture() != null) {
            var cached = new JsonObject();
            cached.addProperty("source", next.texture().source().toString());
            cached.addProperty("value", next.texture().value());
            cached.addProperty("signature", next.texture().signature());
            row.add("texture", cached);
        }
        return row;
    }

    private void persist(BotId id, Profile next) throws IOException {
        if (local != null) LocalRegistration.requireUnchanged(file, host, local, document(rows));
        var row = row(id, next);
        Integer position = positions.putIfAbsent(id, rows.size());
        if (position == null) rows.add(row);
        else rows.set(position, row);
        replace(file, document(rows), local == null);
    }

    static JsonObject document(JsonArray rows) {
        var document = new JsonObject();
        document.add("profiles", rows);
        return document;
    }

    static void replace(Path file, JsonObject document) throws IOException {
        replace(file, document, false);
    }

    private static void replace(Path file, JsonObject document, boolean standaloneProfile) throws IOException {
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        // Standalone profile recovery has always ignored stale regular files. Never reuse one.
        if (standaloneProfile && Files.isRegularFile(temp, LinkOption.NOFOLLOW_LINKS))
            temp = file.resolveSibling(file.getFileName() + "." + UUID.randomUUID() + ".tmp");
        BasicFileAttributes owned = null;
        try {
            try (var channel = FileChannel.open(temp, CREATE_NEW, WRITE, LinkOption.NOFOLLOW_LINKS)) {
                owned = Files.readAttributes(temp, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                var data = ByteBuffer.wrap(document.toString().getBytes(StandardCharsets.UTF_8));
                while (data.hasRemaining()) channel.write(data);
                channel.force(true);
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException failure) {
            // A locked destination may reject the move. Leave foreign or redirected paths untouched.
            if (owned != null) try {
                var now = Files.readAttributes(temp, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (now.isRegularFile() && Objects.equals(owned.fileKey(), now.fileKey())
                        && owned.creationTime().equals(now.creationTime())) Files.delete(temp);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /** Completes after the last save queued so far. Do not wait on the game thread. */
    public synchronized CompletableFuture<Void> flush() { return tail.copy(); }

    /** Drain from the shutdown/IO worker after routing has stopped. Reports asynchronous failures. */
    @Override public void close() {
        CompletableFuture<Void> pending;
        synchronized (this) {
            closed = true;
            pending = tail;
        }
        try {
            pending.join();
        } finally {
            writer.shutdown();
            try {
                lock.close();
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }
    }
}
