package dev.minebot;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** One local admission owns its save until all pending writes and profile locks have drained. */
final class WorldLease {
    private static final Map<Path, CompletableFuture<Void>> TAILS = new ConcurrentHashMap<>();
    private final CompletableFuture<Void> released = new CompletableFuture<>();
    private final CompletableFuture<Void> previous;

    WorldLease(Path world) {
        Path key = world.toAbsolutePath().normalize();
        previous = TAILS.put(key, released);
        released.thenRun(() -> TAILS.remove(key, released));
    }

    boolean ready() {
        return previous == null || previous.isDone();
    }

    void releaseAfter(CompletableFuture<Void> drained) {
        // Even a cancelled waiter must carry forward the preceding world's shutdown.
        var settled = previous == null ? drained : CompletableFuture.allOf(previous, drained);
        settled.whenComplete((ignored, failure) -> released.complete(null));
    }
}
