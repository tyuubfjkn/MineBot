package dev.minebot.world;

import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.carpet.ActionDriver;
import dev.minebot.task.Ticket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Server thread only. After the session tick, call allow before setting the corresponding Carpet input.
 * "move" permits one body tick toward the named cell center. Renew and set direction/input each tick
 * until arrival. "aim" watches the current block ray until release, a change of input, or task retirement.
 * Switching modes releases the previous input. Neither mode cancels vanilla inertia or authorizes world
 * changes. Recheck at the actual effect alongside any skill-specific permission and target checks.
 */
public final class ActionGuard {
    private static final String BLOCKED = "the path is blocked";
    private record Intent(Ticket ticket, BlockPos pos, String action, int bodyTick) {}
    private final Map<BotId, Intent> held = new HashMap<>();
    private final SessionManager sessions;

    public ActionGuard(SessionManager sessions) { this.sessions = sessions; }

    public boolean allow(Ticket ticket, BlockPos pos, String action) {
        if (ticket == null || pos == null || !("move".equals(action) || "aim".equals(action))) return false;
        var id = ticket.bot();
        var task = sessions.task(id).orElse(null);
        if (task == null || !task.isCurrent(ticket)) return false;
        var prior = held.get(id);
        if (prior != null && !prior.action().equals(action)) {
            release(ticket);
            // Releasing use or digging can invoke game callbacks that retire the task.
            if (!task.isCurrent(ticket)) return false;
        }
        var bot = sessions.body(id).orElseThrow();
        var owner = sessions.owner(id).orElseThrow();
        if (!WorldWatch.together(bot, owner)) {
            interrupt(id, "we cannot act together here");
            return false;
        }
        String reason = action.equals("move") ? step(bot, pos) : aim(bot, pos);
        if (reason != null) {
            if (reason.equals(BLOCKED)) {
                // A local obstruction can be routed around without invalidating the plan or request.
                clear(id);
                ActionDriver.release(bot);
            } else interrupt(id, reason);
            return false;
        }
        if (!task.isCurrent(ticket)) return false;
        held.put(id, new Intent(ticket, pos.immutable(), action, bot.tickCount));
        return true;
    }

    /** End the input without cancelling the route. A stale caller cannot release a replacement. */
    public void release(Ticket ticket) {
        var id = ticket.bot();
        var task = sessions.task(id).orElse(null);
        if (task == null || !task.isCurrent(ticket)) return;
        clear(id);
        sessions.body(id).ifPresent(ActionDriver::release);
    }

    public void tick(BotId id) {
        if (sessions.state(id) != SessionManager.State.ONLINE) return;
        var intent = held.get(id);
        if (intent == null) return;
        // Input may have been armed before or after the previous entity tick. Consume it at most once.
        if (intent.action().equals("move") && sessions.body(id).orElseThrow().tickCount != intent.bodyTick()) {
            held.remove(id, intent);
            release(intent.ticket());
            return;
        }
        if (!allow(intent.ticket(), intent.pos(), intent.action())) held.remove(id, intent);
    }

    void clear(BotId id) { held.remove(id); }

    void interrupt(BotId id, String reason) {
        var owner = sessions.owner(id).orElseThrow();
        var name = sessions.registry().displayName(owner.getUUID(), id);
        clear(id);
        sessions.task(id).orElseThrow().interrupt(reason);
        owner.sendSystemMessage(Component.literal(name + " stopped because " + reason + "."));
    }

    private static boolean support(ServerPlayer bot, BlockPos feet) {
        var floor = feet.below();
        var level = bot.level();
        if (!WorldWatch.loaded(level, new AABB(floor))) return false;
        var state = level.getBlockState(floor);
        return !WorldWatch.hazardous(state) && state.isFaceSturdy(level, floor, Direction.UP);
    }

    private static String step(ServerPlayer bot, BlockPos pos) {
        var level = bot.level();
        var feet = bot.blockPosition();
        long dx = (long) pos.getX() - feet.getX(), dz = (long) pos.getZ() - feet.getZ();
        if (Math.abs(dx) + Math.abs(dz) > 1 || Math.abs((long) pos.getY() - feet.getY()) > 1)
            return "the step is too far";
        if (!support(bot, pos) || bot.onGround() && !support(bot, feet)) return "the footing is unsafe";
        var delta = Vec3.atBottomCenterOf(pos).subtract(bot.position());
        var velocity = bot.getDeltaMovement();
        double remaining = delta.x * delta.x + delta.z * delta.z;
        // Do not add thrust when already centered or coasting past the waypoint on the next tick.
        if (remaining <= 0.05 * 0.05 || velocity.x * delta.x + velocity.z * delta.z >= remaining)
            return BLOCKED;
        var start = bot.getBoundingBox();
        var swept = start.expandTowards(delta);
        if (!WorldWatch.loaded(level, swept)) return "I cannot verify the ground";
        if (hazard(bot, swept)) return "there is danger ahead";
        var vertical = delta.y > 0 ? start : start.move(delta.x, 0, delta.z);
        var horizontal = delta.y > 0 ? start.move(0, delta.y, 0) : start;
        if (!level.noCollision(bot, vertical.expandTowards(0, delta.y, 0))
                || !level.noCollision(bot, horizontal.expandTowards(delta.x, 0, delta.z))
                || occupied(bot, swept, entity -> true)) return BLOCKED;
        return null;
    }

    private static boolean hazard(ServerPlayer bot, AABB box) {
        for (var pos : BlockPos.betweenClosed(box.deflate(1.0e-6))) {
            if (WorldWatch.hazardous(bot.level().getBlockState(pos))) return true;
        }
        return false;
    }

    private static String aim(ServerPlayer bot, BlockPos pos) {
        if (!bot.onGround() || !support(bot, bot.blockPosition()) || hazard(bot, bot.getBoundingBox()))
            return "the footing is unsafe";
        var eye = bot.getEyePosition();
        var end = eye.add(bot.getLookAngle().scale(Math.min(5, bot.blockInteractionRange())));
        var level = bot.level();
        if (!WorldWatch.loaded(level, new AABB(eye, end))) return "I cannot verify the target";
        var hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, bot));
        if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(pos)
                || WorldWatch.hazardous(level.getBlockState(pos))) return "the target is not clear";
        var point = hit.getLocation();
        if (occupied(bot, new AABB(eye, point).inflate(1), entity -> {
            var box = entity.getBoundingBox().inflate(entity.getPickRadius());
            return box.contains(eye) || box.contains(point) || box.clip(eye, point).isPresent();
        })) return "someone is in the way";
        return null;
    }

    private static boolean occupied(ServerPlayer bot, AABB area, Predicate<Entity> intersects) {
        var found = new ArrayList<Entity>(1);
        bot.level().getEntities(EntityTypeTest.forClass(Entity.class), area,
                entity -> entity != bot && entity.isAlive() && !entity.isSpectator()
                        && (entity instanceof ServerPlayer || entity.isPickable()) && intersects.test(entity),
                found, 1);
        return !found.isEmpty();
    }
}
