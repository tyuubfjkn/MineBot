package dev.minebot.model;

import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/** Worker-only charges. Dedicated servers share a UTC allowance. Local sessions never touch disk. */
public final class Budget {
    private final Path directory;
    private volatile int limit;
    private final Clock clock;
    private final boolean local;
    private volatile int used;
    private volatile Daily snapshot;
    record Daily(LocalDate day, int used, int remaining) {}

    public Budget(Path directory, int limit, Clock clock) {
        this.directory = directory;
        this.limit = limit;
        this.clock = clock.withZone(ZoneOffset.UTC);
        this.local = false;
    }

    public Budget(int sessionLimit) {
        directory = null;
        clock = null;
        local = true;
        limit(sessionLimit);
    }

    boolean local() { return local; }
    public int remaining() { return local ? Math.max(0, limit - used) : today().map(Daily::remaining).orElse(0); }
    public int used() { return local ? used : today().map(Daily::used).orElse(0); }
    public int limit() { return limit; }

    /** One immutable worker snapshot. Never wait on the usage file from the game thread. */
    Optional<Daily> today() {
        var current = snapshot;
        return current != null && current.day().equals(LocalDate.now(clock)) ? Optional.of(current) : Optional.empty();
    }

    /** Local only. The game thread never waits for HTTP, file access or a dedicated budget lock. */
    public void limit(int value) {
        if (!local || value < 1 || value > 1000) throw new IllegalArgumentException("Expected 1–1000 requests.");
        synchronized (this) { limit = value; }
    }

    /** A dispatch attempt is charged even if the transport fails. Never persist player or request IDs. */
    public boolean tryAcquire(UUID owner, UUID requestId) {
        return tryAcquire(owner, requestId, () -> true);
    }

    boolean tryAcquire(UUID owner, UUID requestId, BooleanSupplier claim) {
        return dispatch(owner, requestId, claim, () -> {});
    }

    /** Keep the worker-only file lock through dispatch so an undone reservation cannot erase another charge. */
    boolean dispatch(UUID owner, UUID requestId, BooleanSupplier claim, Runnable send) {
        if (owner == null || requestId == null || limit <= 0) return false;
        if (local) {
            synchronized (this) {
                if (used >= limit || !claim.getAsBoolean()) return false;
                used++;
            }
            send.run();
            return true;
        }
        return daily(claim, send);
    }

    private synchronized boolean daily(BooleanSupplier claim, Runnable send) {
        snapshot = null;
        try {
            if (directory.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(
                        PosixFilePermissions.fromString("rwx------")));
            } else Files.createDirectories(directory);
            if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) return false;
            try (var channel = FileChannel.open(directory.resolve("usage.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
                 var lock = channel.tryLock()) {
                if (lock == null) return false;
                Path file = directory.resolve("usage.json");
                var today = LocalDate.now(clock);
                int count = 0;
                if (!Files.notExists(file, NOFOLLOW_LINKS)) {
                    if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > 1024) return false;
                    count = readCount(file, today);
                }
                if (count >= limit) {
                    snapshot = new Daily(today, count, 0);
                    return false;
                }
                var next = new JsonObject();
                next.addProperty("date", today.toString());
                next.addProperty("requests", count + 1);
                persist(file, next);
                if (claim.getAsBoolean()) {
                    snapshot = new Daily(today, count + 1, limit - count - 1);
                    send.run();
                    return true;
                }
                next.addProperty("requests", count);
                persist(file, next);
                snapshot = new Daily(today, count, limit - count);
                return false;
            }
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }

    // Check the original number token before any decimal conversion can normalize -0 or 1e0.
    private static int readCount(Path file, LocalDate today) throws IOException {
        try (var reader = new JsonReader(Files.newBufferedReader(file))) {
            reader.setStrictness(Strictness.STRICT);
            LocalDate day = null;
            int requests = -1;
            reader.beginObject();
            while (reader.hasNext()) {
                switch (reader.nextName()) {
                    case "date" -> {
                        if (day != null || reader.peek() != JsonToken.STRING) throw new IOException();
                        String raw = reader.nextString();
                        day = LocalDate.parse(raw);
                        if (!day.toString().equals(raw) || day.isAfter(today)) throw new IOException();
                    }
                    case "requests" -> {
                        if (requests != -1 || reader.peek() != JsonToken.NUMBER) throw new IOException();
                        String raw = reader.nextString();
                        if (!raw.matches("0|[1-9][0-9]{0,9}")) throw new IOException();
                        requests = Integer.parseInt(raw);
                    }
                    default -> throw new IOException();
                }
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT || day == null || requests < 0) throw new IOException();
            return day.equals(today) ? requests : 0;
        }
    }

    private void persist(Path file, JsonObject next) throws IOException {
        Path temp = Files.createTempFile(directory, ".usage-", ".tmp");
        try {
            try (var channel = FileChannel.open(temp, WRITE, NOFOLLOW_LINKS)) {
                var data = ByteBuffer.wrap(next.toString().getBytes(UTF_8));
                while (data.hasRemaining()) channel.write(data);
                channel.force(true);
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
