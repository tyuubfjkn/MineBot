package dev.minebot.nav;

import dev.minebot.bot.SessionManager;
import dev.minebot.carpet.ActionDriver;
import dev.minebot.task.Outcome;
import dev.minebot.task.Outcome.State;
import dev.minebot.task.Ticket;
import dev.minebot.world.WorldWatch;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** One companion, server thread only. No movement state is persisted across plans or sessions. */
public final class FollowTask {
    private static final Outcome CANCELLED = new Outcome(State.CANCELLED, "stale movement", 0);
    private static final Outcome ARRIVED = new Outcome(State.DONE, "arrived", 0);
    private static final Outcome BLOCKED = new Outcome(State.BLOCKED, "No safe route on loaded ground", 0);
    private final SessionManager sessions;
    private final LongSupplier millis;
    private final ArrayDeque<BlockPos> route = new ArrayDeque<>();
    private final ArrayDeque<BlockPos> recent = new ArrayDeque<>();
    private BlockPos exit;
    private final Map<BlockPos, Integer> obstacles = new HashMap<>();
    private Ticket ticket;
    private ServerLevel routeLevel;
    private LocalPath.Search search;
    private BlockPos destination;
    private Vec3 lastOwner;
    private boolean chasing;
    private int lastProgress;
    private int waits;
    private long lastMillis;
    private long stalledMillis;
    private long longestInterval;
    private long secondLongestInterval;
    private String waiting;
    private BlockPos checked;
    private int retryAt;

    public FollowTask(SessionManager sessions) {
        this(sessions, () -> System.nanoTime() / 1_000_000);
    }

    FollowTask(SessionManager sessions, LongSupplier millis) {
        this.sessions = sessions;
        this.millis = millis;
    }

    public boolean searching() { return search != null; }

    public void clear() {
        if (ticket != null) sessions.reservations().leavePassage(ticket);
        ticket = null;
        routeLevel = null;
        exit = null;
        recent.clear();
        route.clear();
        obstacles.clear();
        search = null;
        destination = null;
        lastOwner = null;
        chasing = false;
        waiting = null;
        checked = null;
    }

    public Outcome tick(Ticket t, ServerPlayer owner, boolean once) {
        var slot = sessions.task(t.bot()).orElse(null);
        if (slot == null || !slot.isCurrent(t) || sessions.owner(t.bot()).orElse(null) != owner) return CANCELLED;
        var bot = sessions.requireBody(t.bot());
        if (!once && slot.continuousFollow()) {
            if (owner.level() != bot.level() || bot.distanceToSqr(owner) >= 144)
                return catchUp(t, owner, bot);
            if (waiting != null) clear();
        }
        var result = advance(t, owner, bot, owner.blockPosition(), true);
        if (result == ARRIVED && !once) return slot.outcome();
        if ((result == ARRIVED || result == BLOCKED) && slot.finish(t, result.state(), result.reason())) {
            sessions.notifyOwner(t.bot(), owner, " · " + result.reason() + ".");
        }
        return result;
    }

    private Outcome catchUp(Ticket t, ServerPlayer owner, ServerPlayer bot) {
        if (waiting == null || !t.equals(ticket)) {
            clear();
            sessions.guard().release(t);
            if (sessions.task(t.bot()).filter(slot -> slot.isCurrent(t)).isEmpty()) return CANCELLED;
            ticket = t;
        }
        var slot = sessions.requireTask(t.bot());
        String reason;
        if (owner.level() != bot.level()) reason = "Waiting for you in the same dimension.";
        else if (bot.isPassenger() || bot.isVehicle() || bot.isSleeping() || owner.isPassenger() || owner.isVehicle())
            reason = "Waiting to catch up on foot.";
        else {
            var center = owner.blockPosition();
            if (center.equals(checked) && bot.tickCount < retryAt) return slot.outcome();
            checked = center;
            retryAt = bot.tickCount + 5;
            for (var column : BlockPos.spiralAround(center, 3, Direction.EAST, Direction.SOUTH)) {
                if (column.equals(center)) continue;
                for (int dy : List.of(0, 1, -1)) {
                    var feet = column.above(dy);
                    if (Vec3.atBottomCenterOf(feet).distanceToSqr(owner.position()) > 16) continue;
                    if (!sessions.guard().catchUp(t, bot, owner, feet)) continue;
                    clear();
                    slot.action(t);
                    return slot.outcome();
                }
            }
            reason = "Waiting for a safe, unoccupied landing on loaded ground.";
        }
        if (!slot.isCurrent(t) || sessions.owner(t.bot()).orElse(null) != owner) return CANCELLED;
        if (!reason.equals(waiting)) {
            waiting = reason;
            sessions.notifyOwner(t.bot(), owner, " · " + reason);
        }
        return slot.outcome();
    }

    /** Move to a fixed stance for a skill. Its caller retains responsibility for ending the step. */
    public Outcome walkTo(Ticket t, ServerPlayer owner, BlockPos feet) {
        var slot = sessions.task(t.bot()).orElse(null);
        if (slot == null || !slot.isCurrent(t) || sessions.owner(t.bot()).orElse(null) != owner) return CANCELLED;
        return advance(t, owner, sessions.requireBody(t.bot()), feet.immutable(), false);
    }

    private void progress(ServerPlayer bot) {
        waits = 0;
        lastProgress = bot.tickCount;
        stalledMillis = 0;
        longestInterval = 0;
        secondLongestInterval = 0;
    }

    private void countInterval(long elapsed) {
        stalledMillis += elapsed;
        if (elapsed >= longestInterval) {
            secondLongestInterval = longestInterval;
            longestInterval = elapsed;
        } else {
            secondLongestInterval = Math.max(secondLongestInterval, elapsed);
        }
    }

    private Outcome advance(Ticket t, ServerPlayer owner, ServerPlayer bot, BlockPos goal, boolean following) {
        var slot = sessions.requireTask(t.bot());
        var guard = sessions.guard();
        if (!owner.isAlive() || !bot.isAlive() || owner.level() != bot.level()
                || routeLevel != null && ticket.equals(t) && routeLevel != bot.level()) {
            guard.release(t);
            clear();
            return BLOCKED;
        }
        // Finish clearing the last mouth before settling within the normal follow radius.
        // Only an existing walk can have an exit. Idle, stopped and waiting actors stay put.
        boolean blockingExit = t.equals(ticket) && exit != null
                && new AABB(exit).deflate(0.2, 0, 0.2).intersects(bot.getBoundingBox());
        boolean follow = following && slot.plan().getFirst().action().equals("follow");
        double gap = bot.distanceToSqr(owner);
        if (bot.onGround() && (following ? !blockingExit && gap <= (follow ? 2.8 * 2.8 : 12.25)
                && WorldWatch.loaded(bot.level(), new AABB(bot.getEyePosition(), owner.getEyePosition()))
                && bot.hasLineOfSight(owner) : bot.position().distanceToSqr(Vec3.atBottomCenterOf(goal)) <= 0.025)) {
            if (t.equals(ticket)) guard.release(t);
            clear();
            return ARRIVED;
        }
        long now = millis.getAsLong();
        if (!t.equals(ticket)) {
            clear();
            ticket = t;
            routeLevel = bot.level();
            progress(bot);
        } else countInterval(now - lastMillis);
        lastMillis = now;
        // A stationary owner is already reached at wolf pace. Sprint only to close a moving gap.
        chasing = follow && (gap >= 36 || chasing && gap > 16) && lastOwner != null
                && gap > bot.position().distanceToSqr(lastOwner) + 0.01;
        lastOwner = follow ? owner.position() : null;
        // A moving owner can legitimately lead us back over the route we just traversed.
        if (!goal.equals(destination)) recent.clear();
        if (!route.isEmpty() && bot.onGround() && reached(bot)) {
            var reached = route.removeFirst();
            // A temporary obstruction can bounce a route between the same two dead ends.
            // Replaying those waypoints must not reset the deadline indefinitely.
            if (!recent.contains(reached)) {
                if (recent.size() == 32) recent.removeFirst();
                recent.addLast(reached);
                progress(bot);
            }
        }
        // Only discount the excess of one isolated gap since the last new waypoint.
        // Two equally slow intervals count in full, including the first one.
        long withoutPause = stalledMillis - (longestInterval - secondLongestInterval);
        if (bot.tickCount - lastProgress >= (waits > 0 ? 90 : 45)
                || withoutPause >= (waits > 0 ? 5000 : 3000)) {
            guard.release(t);
            clear();
            return BLOCKED;
        }
        // Refresh before braking for the owner's old position at the end of a clear straight.
        boolean extend = chasing && route.size() == 2 && straight(bot);
        if (bot.onGround() && destination != null && !destination.equals(goal)
                && (!following || destination.distSqr(goal) >= 4 && (extend || routeHeadsAway(bot, goal)))) {
            route.clear();
            search = null;
        }
        // A* omits the start. A fixed stance can still require a guarded correction inside it.
        if (!following && route.isEmpty() && bot.onGround() && bot.blockPosition().equals(goal)) {
            destination = goal;
            search = null;
            route.add(goal);
        }
        if (route.isEmpty()) {
            if (!bot.onGround()) return slot.outcome();
            // Keep expanding the bounded terrain sample during a multi-tick search.
            var view = sessions.watch().capture(owner, t.bot(), goal);
            if (search == null) {
                destination = goal;
                obstacles.values().removeIf(until -> until <= bot.tickCount);
                var approach = following ? goal.relative(owner.getDirection().getOpposite(), 3) : goal;
                search = new LocalPath.Search(view, goal, obstacles.keySet(), approach,
                        sessions.reservations().occupied(t));
            }
            var path = search.advance(64);
            if (path == null) return slot.outcome();
            search = null;
            route.addAll(path);
            if (route.isEmpty()) return slot.outcome();
        }
        var next = route.getFirst();
        if (bot.onGround() && !next.equals(bot.blockPosition())) {
            if (!WorldWatch.supported(bot.level(), next) && WorldWatch.supported(bot.level(), bot.blockPosition())) {
                guard.release(t);
                obstacles.put(next, bot.tickCount + 10);
                route.clear();
                return slot.outcome();
            }
            var lane = sessions.watch().passage(bot.level(), bot.blockPosition(), next);
            if (!sessions.reservations().enter(t, lane)) {
                guard.release(t);
                if (++waits % 6 == 0) route.clear();
                return slot.outcome();
            }
            if (!lane.isEmpty()) exit = lane.getLast();
        }
        boolean align = alignDoor(bot, next);
        if (align) next = bot.blockPosition();
        var delta = Vec3.atBottomCenterOf(next).subtract(bot.position());
        double distance = delta.horizontalDistance();
        var velocity = bot.getDeltaMovement();
        double coast = velocity.x * delta.x + velocity.z * delta.z;
        if (distance < 0.005 || coast >= distance * distance) return slot.outcome();
        if (!sessions.reservations().step(t, next) || !guard.allow(t, next, "move")) {
            if (!slot.isCurrent(t)) return CANCELLED;
            if (bot.onGround()) {
                obstacles.put(next, bot.tickCount + 10);
                route.clear();
            }
            return slot.outcome();
        }
        boolean jump = bot.onGround() && delta.y > 0.6;
        boolean straight = !align && straight(bot);
        float forward = straight ? 1 : (float) Math.clamp((distance - 1.7 * coast / distance) * 3, 0, 1);
        if (jump) forward = 0.65F;
        if (follow && gap < 16) forward *= (float) Math.clamp((Math.sqrt(gap) - 2) / 2, 0.45, 1);
        boolean sprint = chasing && straight && runway(t, bot);
        ActionDriver.walk(bot, delta, forward, jump, sprint);
        if (forward > 0 || jump) slot.action(t);
        return slot.outcome();
    }

    private boolean runway(Ticket ticket, ServerPlayer bot) {
        // Keep two straight waypoints in reserve to brake ahead of bends and steps.
        if (route.size() < 3) return false;
        var nodes = route.iterator();
        var next = nodes.next();
        var after = nodes.next();
        var along = Direction.getNearest(after.subtract(next), null);
        return nodes.next().equals(after.relative(along)) && sessions.guard().canSprint(ticket, bot, along);
    }

    // A 0.6-wide player centred beside a 3/16 door leaf has just 0.0125 blocks to spare.
    // Correct cross-track drift before entering. The live sweep still checks the entire hitbox.
    private static boolean alignDoor(ServerPlayer bot, BlockPos next) {
        var feet = bot.blockPosition();
        if (!bot.onGround() || next.equals(feet) || next.getY() != feet.getY()
                || !WorldWatch.loaded(bot.level(), new AABB(next))) return false;
        var state = bot.level().getBlockState(next);
        if (!(state.getBlock() instanceof DoorBlock) || !state.getValue(DoorBlock.OPEN)) return false;
        var centre = Vec3.atBottomCenterOf(feet).subtract(bot.position());
        boolean alongX = next.getX() != feet.getX();
        double offset = alongX ? centre.z : centre.x;
        double drift = alongX ? bot.getDeltaMovement().z : bot.getDeltaMovement().x;
        return Math.abs(offset) > 0.009 || Math.abs(offset - 2 * drift) > 0.009;
    }

    private boolean routeHeadsAway(ServerPlayer bot, BlockPos goal) {
        return route.isEmpty() || route.getLast().distSqr(goal) >= bot.blockPosition().distSqr(goal);
    }

    private boolean reached(ServerPlayer bot) {
        return bot.position().distanceToSqr(Vec3.atBottomCenterOf(route.getFirst())) <= (straight(bot) ? 0.10 : 0.025);
    }

    private boolean straight(ServerPlayer bot) {
        if (route.size() < 2 || !bot.onGround()) return false;
        var nodes = route.iterator();
        var next = nodes.next();
        var after = nodes.next();
        var delta = Vec3.atBottomCenterOf(next).subtract(bot.position());
        if (Math.abs(delta.y) > 1e-5 || after.getY() != next.getY()) return false;
        double forward = delta.x * (after.getX() - next.getX()) + delta.z * (after.getZ() - next.getZ());
        return forward > 0.98 * delta.horizontalDistance();
    }
}
