package dev.minebot.world;

import dev.minebot.bot.BotId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;

/** One server-thread permit. The original player instance is the unrepeatable session token. */
final class LocalWorkArea<S> {
    private static final int RADIUS = 16;
    private static final long LIFETIME = TimeUnit.MINUTES.toNanos(10);
    private record Scope<S>(S session, UUID owner, String dimension, BlockPos center, List<BotId> members,
                            String description) {}
    private final Thread thread = Thread.currentThread();
    private final LongSupplier nanos;
    private final Consumer<BotId> cancelTask;
    private Scope<S> scope;
    private boolean active;
    private boolean cancelling;
    private long started;

    LocalWorkArea(LongSupplier nanos, Consumer<BotId> cancel) {
        this.nanos = nanos;
        this.cancelTask = cancel;
    }

    private void requireThread() {
        if (Thread.currentThread() != thread) throw new IllegalStateException("Server thread required");
    }

    String preview(S session, UUID owner, String dimension, BlockPos center, Map<BotId, String> members) {
        requireThread();
        if (cancelling || members.isEmpty()) throw new IllegalArgumentException("Work area unavailable.");
        var p = center.immutable();
        var description = dimension + " (" + p.toShortString() + ")"
                + " X " + bounds(p.getX()) + " Y " + bounds(p.getY()) + " Z " + bounds(p.getZ())
                + " · " + String.join(", ", members.values());
        var previous = scope;
        scope = new Scope<>(session, owner, dimension, p, List.copyOf(members.keySet()), description);
        active = false;
        started = nanos.getAsLong();
        cancel(previous);
        return status();
    }

    private static String bounds(int v) {
        return (v - RADIUS) + ".." + (v + RADIUS);
    }

    void confirm(S session, UUID owner, String dimension) {
        requireThread();
        if (cancelling || active || !matches(session, owner, dimension) || expired())
            throw new IllegalArgumentException("Preview the work area first.");
        // Drain any old work submitted while closed. A revoke during release must win.
        cancel(scope);
        if (scope == null || expired()) throw new IllegalArgumentException("Work preview cancelled.");
        started = nanos.getAsLong();
        active = true;
    }

    void revoke() {
        requireThread();
        var previous = scope;
        scope = null;
        active = false;
        cancel(previous);
    }

    private void cancel(Scope<S> previous) {
        if (previous == null || cancelling) return;
        cancelling = true;
        try {
            previous.members.forEach(cancelTask);
        } finally {
            cancelling = false;
        }
    }

    private boolean expired() {
        long elapsed = nanos.getAsLong() - started;
        return elapsed < 0 || elapsed >= LIFETIME;
    }

    void tick(Predicate<S> valid) {
        requireThread();
        if (scope != null && (expired() || !valid.test(scope.session))) revoke();
    }

    String status() {
        requireThread();
        if (scope != null && expired()) revoke();
        if (scope == null) return "Off";
        if (!active) return "Preview · 10 min after confirmation · " + scope.description;
        long seconds = TimeUnit.NANOSECONDS.toSeconds(nanos.getAsLong() - started);
        return "Active · " + (TimeUnit.NANOSECONDS.toSeconds(LIFETIME) - seconds) + "s left · " + scope.description;
    }

    private boolean matches(S session, UUID owner, String dimension) {
        return scope != null && scope.session == session && scope.owner.equals(owner)
                && scope.dimension.equals(dimension);
    }

    /** Deny expired effects immediately, even inside a native callback. Drain on the next tick. */
    boolean permits(S session, UUID owner, String dimension, BotId id, BlockPos pos) {
        requireThread();
        return active && matches(session, owner, dimension) && scope.members.contains(id)
                && Math.abs((long) scope.center.getX() - pos.getX()) <= RADIUS
                && Math.abs((long) scope.center.getY() - pos.getY()) <= RADIUS
                && Math.abs((long) scope.center.getZ() - pos.getZ()) <= RADIUS && !expired();
    }
}
