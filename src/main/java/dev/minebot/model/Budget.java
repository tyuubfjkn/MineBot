package dev.minebot.model;

import com.google.gson.JsonObject;
import dev.minebot.bot.ProfileStore;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/** All disk operations are worker-only. One shared UTC allowance covers all players and retries. */
public final class Budget {
    private final Path directory;
    private final int limit;
    private final Clock clock;

    public Budget(Path directory, int limit, Clock clock) {
        this.directory = directory;
        this.limit = limit;
        this.clock = clock.withZone(ZoneOffset.UTC);
    }

    /** A dispatch attempt is charged even if the transport fails. Never persist player or request IDs. */
    public boolean tryAcquire(UUID owner, UUID requestId) {
        return tryAcquire(owner, requestId, () -> true);
    }

    /** Keep the worker-only file lock through dispatch so an undone reservation cannot erase another charge. */
    synchronized boolean tryAcquire(UUID owner, UUID requestId, BooleanSupplier dispatch) {
        if (owner == null || requestId == null || limit <= 0) return false;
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
                    var old = ProfileStore.readObject(file);
                    if (!old.keySet().equals(Set.of("date", "requests"))) return false;
                    var day = LocalDate.parse(old.get("date").getAsString());
                    var requests = old.getAsJsonPrimitive("requests");
                    if (!requests.isNumber() || !requests.getAsString().matches("0|[1-9][0-9]{0,9}")) return false;
                    int previous = Integer.parseInt(requests.getAsString());
                    if (day.isAfter(today)) return false;
                    if (day.equals(today)) count = previous;
                }
                if (count >= limit) return false;
                var next = new JsonObject();
                next.addProperty("date", today.toString());
                next.addProperty("requests", count + 1);
                persist(file, next);
                if (dispatch.getAsBoolean()) return true;
                next.addProperty("requests", count);
                persist(file, next);
                return false;
            }
        } catch (IOException | RuntimeException unavailable) {
            return false;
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
