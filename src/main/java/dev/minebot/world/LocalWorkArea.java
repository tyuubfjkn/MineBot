package dev.minebot.world;

import dev.minebot.bot.BotId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;

/** One server-thread permit. The original player instance is the unrepeatable session token. */
final class LocalWorkArea<S> {
    private static final int RADIUS = 16;
    private static final long LIFETIME = TimeUnit.MINUTES.toNanos(10);
    private record Roster(List<BotId> ids, List<String> names) {
        Roster(Map<BotId, String> members) {
            this(List.copyOf(members.keySet()), List.copyOf(members.values()));
        }
    }
    private record Scope<S>(S session, UUID owner, String dimension, BlockPos center, Roster members,
                            String description) {}
    private final Thread thread = Thread.currentThread();
    private final LongSupplier nanos;
    private final Consumer<BotId> cancelTask;
    private final Function<S, Map<BotId, String>> currentMembers;
    private Scope<S> scope;
    private boolean active;
    private boolean cancelling;
    private long started;
    private long previewNumber;

    LocalWorkArea(LongSupplier nanos, Consumer<BotId> cancel, Function<S, Map<BotId, String>> currentMembers) {
        this.nanos = nanos;
        this.cancelTask = cancel;
        this.currentMembers = currentMembers;
    }

    private void requireThread() {
        if (Thread.currentThread() != thread) throw new IllegalStateException("Server thread required");
    }

    String preview(S session, UUID owner, String dimension, BlockPos center) {
        requireThread();
        var members = new Roster(currentMembers.apply(session));
        if (cancelling || members.ids.isEmpty()) throw new IllegalArgumentException("Work area unavailable.");
        var p = center.immutable();
        var description = dimension + " (" + p.toShortString() + ")"
                + " X " + bounds(p.getX()) + " Y " + bounds(p.getY()) + " Z " + bounds(p.getZ());
        var previous = scope;
        scope = new Scope<>(session, owner, dimension, p, members, description);
        previewNumber++;
        active = false;
        started = nanos.getAsLong();
        cancel(previous);
        return status();
    }

    private static String label(String name) {
        return name.codePointCount(0, name.length()) <= 24 ? name
                : name.substring(0, name.offsetByCodePoints(0, 24)) + "…";
    }

    private boolean sameRoster() {
        return scope.members.equals(new Roster(currentMembers.apply(scope.session)));
    }

    private static String bounds(int v) {
        return (v - RADIUS) + ".." + (v + RADIUS);
    }

    void confirm(S session, UUID owner, String dimension) {
        requireThread();
        if (cancelling || active || !matches(session, owner, dimension) || expired())
            throw new IllegalArgumentException("Preview the work area first.");
        // A release callback may revoke a permit or change the roster. Check again before granting.
        if (!sameRoster()) {
            revoke();
            throw new IllegalArgumentException("Companions changed. Preview the work area again.");
        }
        cancel(scope);
        if (scope == null || expired() || !sameRoster()) {
            scope = null;
            throw new IllegalArgumentException("Work preview cancelled. Preview the work area again.");
        }
        started = nanos.getAsLong();
        active = true;
    }

    /** Revoking a single member never renews the permit or includes later registrations. */
    void remove(BotId id) {
        requireThread();
        if (scope == null || !scope.members.ids.contains(id)) return;
        if (!active || scope.members.ids.size() == 1) {
            revoke();
            return;
        }
        var kept = new java.util.LinkedHashMap<BotId, String>();
        for (int i = 0; i < scope.members.ids.size(); i++) {
            var member = scope.members.ids.get(i);
            if (!member.equals(id)) kept.put(member, scope.members.names.get(i));
        }
        scope = new Scope<>(scope.session, scope.owner, scope.dimension, scope.center, new Roster(kept), scope.description);
        cancelTask.accept(id);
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
            previous.members.ids.forEach(cancelTask);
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
        if (scope != null && (expired() || !valid.test(scope.session) || !active && !sameRoster())) revoke();
    }

    String status() {
        requireThread();
        if (scope != null && expired()) revoke();
        if (scope == null) return "Off";
        String details = scope.description + " · "
                + String.join(", ", scope.members.names.stream().map(LocalWorkArea::label).toList());
        if (!active) return "Preview · 10 min after confirmation · #" + previewNumber + " · " + details;
        long seconds = TimeUnit.NANOSECONDS.toSeconds(nanos.getAsLong() - started);
        return "Active · " + (TimeUnit.NANOSECONDS.toSeconds(LIFETIME) - seconds) + "s left · " + details;
    }

    private boolean matches(S session, UUID owner, String dimension) {
        return scope != null && scope.session == session && scope.owner.equals(owner)
                && scope.dimension.equals(dimension);
    }

    /** Deny expired effects immediately, even inside a native callback. Drain on the next tick. */
    boolean permits(S session, UUID owner, String dimension, BotId id, BlockPos pos) {
        requireThread();
        return active && matches(session, owner, dimension) && scope.members.ids.contains(id)
                && Math.abs((long) scope.center.getX() - pos.getX()) <= RADIUS
                && Math.abs((long) scope.center.getY() - pos.getY()) <= RADIUS
                && Math.abs((long) scope.center.getZ() - pos.getZ()) <= RADIUS && !expired();
    }
}
