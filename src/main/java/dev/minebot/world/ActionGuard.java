package dev.minebot.world;

import dev.minebot.bot.BotId;
import dev.minebot.bot.CompanionModes;
import dev.minebot.bot.SessionManager;
import dev.minebot.carpet.ActionDriver;
import dev.minebot.display.StatusText;
import dev.minebot.survival.LawPolicy;
import dev.minebot.survival.Vitals;
import dev.minebot.task.Step;
import dev.minebot.task.Ticket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.FallingBlock;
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
    public enum Alert { NONE, PLAYER_DANGER, SELF_DANGER }
    static final String HANGING_SPIKE = "a hanging spike could fall";
    private static final String BLOCKED = "the path is blocked";
    private record Intent(Ticket ticket, BlockPos pos, String action, int bodyTick, BooleanSupplier edge) {}
    private final Map<BotId, Intent> held = new HashMap<>();
    private final Map<BotId, LocalSafety> watches = new HashMap<>();
    private final Map<BotId, DamageWindow> injuries = new HashMap<>();
    private final LocalSafety warnings = new LocalSafety();
    private int warningTick;
    private record Escape(Sidestep step, ServerPlayer body, ServerPlayer owner, Vec3 origin, int armedAt) {}
    private final Map<BotId, Escape> escapes = new HashMap<>();
    private final SessionManager sessions;

    public ActionGuard(SessionManager sessions) { this.sessions = sessions; }

    public Alert alert(BotId id) {
        var bot = sessions.body(id).orElse(null);
        return bot == null || !watches.containsKey(id) ? Alert.NONE : watches.get(id).alert(bot);
    }

    /** Only scan loaded space. Hostile sightings block work at the site, never an escape order. */
    public static boolean visibleHostile(ServerPlayer bot) {
        var area = bot.getBoundingBox().inflate(8);
        for (var mob : bot.level().getEntitiesOfClass(Mob.class, area,
                entity -> entity instanceof Enemy && entity.isAlive() && !entity.isInvisible()
                        && entity.distanceToSqr(bot) <= 64)) {
            if (WorldWatch.loaded(bot.level(), new AABB(bot.getEyePosition(), mob.getEyePosition()))
                    && bot.hasLineOfSight(mob)) return true;
        }
        return false;
    }

    private boolean stopUnsafeWork(BotId id, ServerPlayer bot) {
        var task = sessions.task(id).orElse(null);
        if (task == null || task.plan().isEmpty() || task.pause().isPresent()) return false;
        String verb = task.plan().getFirst().action();
        if (!verb.equals("mine_iron") && !verb.equals("bridge") && !verb.equals("deliver")) return false;
        if (!visibleHostile(bot)) return false;
        interrupt(id, "a hostile mob is close to the work site");
        return true;
    }

    /** A command can arrive between monitor ticks. Sample immediate danger again on resume. */
    public boolean safeToResume(BotId id) {
        var bot = sessions.body(id).orElse(null);
        var owner = sessions.owner(id).orElse(null);
        return bot != null && owner != null && WorldWatch.together(bot, owner)
                && alert(id) == Alert.NONE && LocalSafety.danger(bot) == null && LocalSafety.danger(owner) == null;
    }

    /** A visible player can be in range of several companions with different body clocks. */
    private boolean firstWarning(ServerPlayer player, String reason) {
        int tick = player.level().getServer().getTickCount();
        if (warningTick != tick) {
            warnings.expire(tick);
            warningTick = tick;
        }
        return warnings.observe(player, reason, tick);
    }

    /** Sample health each tick and tell Needs whether this low-health episode was already announced. */
    public boolean observeHealth(BotId id, Vitals vitals) {
        var window = injuries.get(id);
        return window != null && window.observeHealth(vitals.lowHealth());
    }

    private String injury(BotId id, ServerPlayer bot) {
        var values = Vitals.read(bot);
        var source = bot.getLastDamageSource();
        String cause = source == null ? "damage" : source.getMsgId();
        if (!injuries.computeIfAbsent(id, ignored -> new DamageWindow())
                .report(cause, bot.tickCount, values.lowHealth())) return "";
        return " " + StatusText.health(values) + (values.lowHealth() ? " (low health)." : ".");
    }

    private void warn(BotId id, ServerPlayer victim, String danger, boolean hit) {
        var bot = sessions.body(id).orElse(null);
        var owner = sessions.owner(id).orElse(null);
        if (bot == null || owner == null) return;
        boolean self = victim == bot;
        boolean notify = false;
        if (danger != null) {
            boolean fresh = watches.computeIfAbsent(id, ignored -> new LocalSafety())
                    .observe(victim, danger, bot.tickCount);
            notify = self ? fresh : firstWarning(victim, danger);
        }
        if (!self && victim != owner) {
            if (notify) victim.sendSystemMessage(Component.literal("Watch out for " + danger + "."));
            return;
        }

        var slot = sessions.task(id).orElse(null);
        if (slot == null) return;
        boolean keepFollowing = slot.continuousFollow() && danger == null;
        var pending = slot.pending().orElse(null);
        String health = self && hit ? injury(id, bot) : "";
        String reason = danger != null ? danger : self ? "I took damage" : "you took damage";
        String message;
        String progress = "";
        if (keepFollowing && pending != null) {
            // A pending construction request can coexist with a separately authorized direct follow.
            slot.reject(pending, reason);
            message = " stopped checking the request because " + reason + ".";
        } else if (!keepFollowing && (pending != null || !slot.plan().isEmpty())) {
            boolean onlyFollow = slot.continuousFollow() && pending == null;
            progress = sessions.runner().miningProgress(id);
            clear(id);
            slot.interrupt(reason);
            // A conversation can be holding a previous job without owning a slot.pending() ticket.
            if (sessions.task(id).orElse(null) != slot || slot.active().isPresent() || slot.pending().isPresent()) return;
            sessions.agents().cancel(id);
            // All observers still stop. Deduplicate only the common danger to a followed owner,
            // never a private work receipt, even if this hazard or injury was already announced.
            if (onlyFollow && !self && !notify) return;
            message = danger != null ? " stopped because of " + danger + "."
                    : self ? " stopped after taking damage." : " stopped because you took damage.";
        } else if (notify) {
            message = self ? " is in danger from " + danger + "." : " warning! Watch out for " + danger + ".";
        } else {
            if (health.isEmpty()) return;
            message = " was hurt.";
        }
        if (sessions.body(id).orElse(null) == bot) sessions.notifyOwner(id, owner, message + health + progress);
    }

    public void damage(BotId id, ServerPlayer player) {
        var bot = sessions.body(id).orElse(null);
        if (bot == null || !player.isAlive() || player != bot && sessions.owner(id).orElse(null) != player) return;
        sessions.watch().damage(id, player != bot);
        var danger = player == bot || LocalSafety.visible(bot, player) ? LocalSafety.danger(player) : null;
        warn(id, player, danger, true);
    }

    public boolean allow(Ticket ticket, BlockPos pos, String action) {
        return allow(ticket, pos, action, null);
    }

    private boolean allow(Ticket ticket, BlockPos pos, String action, BlockPos placement) {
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
        var bot = sessions.body(id).orElse(null);
        var owner = sessions.owner(id).orElse(null);
        if (bot == null || owner == null || stopUnsafeWork(id, bot)) return false;
        if (escapes.remove(id) != null) ActionDriver.release(bot);
        if (!task.isCurrent(ticket)) return false;
        if (!WorldWatch.together(bot, owner)) {
            interrupt(id, "we cannot act together here");
            return false;
        }
        var threatened = new HashSet<UUID>();
        String reason = action.equals("move")
                ? (sessions.reservations().obstructed(ticket, pos) ? BLOCKED : step(bot, pos))
                : aim(bot, pos, placement, threatened);
        if (action.equals("aim") && reason == null && task.plan().getFirst().action().equals("mine_iron")
                && !safeChange(ticket, pos, "break")) return false;
        var view = Observation.local(bot.position(), owner.position(), reason == null ? "" : reason, threatened, null);
        var decision = LawPolicy.decide(view, new Step(action, "", 0), task.isCurrent(ticket), task.held());
        if (!decision.allowed()) {
            if (!task.isCurrent(ticket)) return false;
            if (decision.reason().equals(BLOCKED)) {
                // A local obstruction can be routed around without invalidating the plan or request.
                clear(id);
                ActionDriver.release(bot);
            } else refuse(id, decision);
            return false;
        }
        if (!task.isCurrent(ticket) || sessions.task(id).orElse(null) != task) return false;
        held.put(id, new Intent(ticket, pos.immutable(), action, bot.tickCount, null));
        return true;
    }

    /** A crouched backstep can cross the cell boundary while still standing on the intended support. */
    public boolean allowBackstep(Ticket ticket, BlockPos floor, BooleanSupplier segmentSafe) {
        var id = ticket.bot();
        var slot = sessions.task(id).orElse(null);
        if (slot == null || !slot.isCurrent(ticket) || !slot.plan().getFirst().action().equals("bridge")) return false;
        var bot = sessions.body(id).orElse(null);
        var owner = sessions.owner(id).orElse(null);
        if (bot == null || owner == null) return false;
        if (stopUnsafeWork(id, bot) || !safeToResume(id) || !contact(bot, floor) || !segmentSafe.getAsBoolean()) return false;
        var view = Observation.local(bot.position(), owner.position(), "", Set.of(), null);
        if (!LawPolicy.decide(view, new Step("move", "", 0), slot.isCurrent(ticket), slot.held()).allowed()
                || sessions.task(id).orElse(null) != slot)
            return false;
        held.put(id, new Intent(ticket, floor, "move", bot.tickCount, segmentSafe));
        return true;
    }

    private static boolean contact(ServerPlayer bot, BlockPos floor) {
        return bot.onGround() && Math.abs(bot.getY() - floor.getY() - 1) < 1e-5
                && bot.getBoundingBox().move(0, -0.01, 0).intersects(new AABB(floor))
                && support(bot, floor.above());
    }

    /** Additional live safety veto at the effect. Skill-specific target, tool and zone checks still apply. */
    public boolean allowEffect(Ticket ticket, BlockPos aim, BlockPos affected, String effect) {
        if (ticket == null || aim == null || affected == null) return false;
        var slot = sessions.task(ticket.bot()).orElse(null);
        if (slot == null || !slot.isCurrent(ticket)) return false;
        String action = slot.plan().getFirst().action();
        if ("break".equals(effect))
            return action.equals("mine_iron") && affected.equals(aim) && allow(ticket, aim, "aim");
        return "place".equals(effect) && action.equals("bridge") && aim.distManhattan(affected) == 1
                && allow(ticket, aim, "aim", affected) && safeChange(ticket, affected, effect);
    }

    /** Issuance uses no ticket. A throw additionally requires the exact current delivery order. */
    public boolean allowHandoff(BotId id, Ticket ticket) {
        if (!safeToResume(id)) return false;
        var bot = sessions.body(id).orElse(null);
        if (bot == null || visibleHostile(bot)) return false;
        var owner = sessions.owner(id).orElse(null);
        var slot = sessions.task(id).orElse(null);
        if (owner == null || slot == null) return false;
        if (bot.distanceToSqr(owner) > 3.5 * 3.5 || !bot.onGround() || owner.isSpectator()
                || !CompanionModes.playable(bot.gameMode()) || bot.isPassenger() || bot.isSleeping()) return false;
        var corridor = bot.getBoundingBox().minmax(owner.getBoundingBox());
        var level = bot.level();
        if (!WorldWatch.loaded(level, corridor.inflate(2)) || !bot.hasLineOfSight(owner)
                || LocalSafety.falling(bot, corridor)) return false;
        var start = bot.position();
        var end = owner.position();
        for (int i = 0; i <= 16; i++) {
            var at = start.lerp(end, i / 16.0);
            var path = bot.getBoundingBox().move(at.subtract(start)).deflate(1.0e-5);
            if (!support(bot, BlockPos.containing(at)) || !level.noBlockCollision(bot, path)
                    || hazard(bot, path) || occupied(bot, path.inflate(1.5), entity -> entity != owner
                            && (entity instanceof ServerPlayer || entity.getBoundingBox().intersects(path)))) return false;
        }
        var view = Observation.local(start, end, "", Set.of(), null);
        boolean current = ticket == null || slot.isCurrent(ticket) && slot.plan().getFirst().action().equals("deliver");
        return LawPolicy.decide(view, new Step("deliver", "owner", 0), current, ticket != null && slot.held()).allowed()
                && sessions.task(id).orElse(null) == slot;
    }

    public boolean allowMiningSite(Ticket ticket, BlockPos pos) {
        var slot = sessions.task(ticket.bot()).orElse(null);
        return slot != null && slot.isCurrent(ticket) && slot.plan().getFirst().action().equals("mine_iron")
                && safeChange(ticket, pos, "break");
    }

    public static boolean unstable(ServerPlayer bot, BlockPos pos) {
        var level = bot.level();
        if (!WorldWatch.loaded(level, new AABB(pos).inflate(1))
                || LocalSafety.hanging(bot, pos)
                || level.getBlockState(pos.above()).getBlock() instanceof FallingBlock
                || !level.getEntitiesOfClass(FallingBlockEntity.class, new AABB(pos).expandTowards(0, 3, 0)).isEmpty())
            return true;
        for (var side : Direction.values())
            if (!level.getFluidState(pos.relative(side)).isEmpty()) return true;
        return false;
    }

    static Observation.Risk changeRisk(ServerPlayer bot, BlockPos pos, boolean placing) {
        var level = bot.level();
        var cell = new AABB(pos);
        if (!WorldWatch.loaded(level, cell.inflate(1)))
            return new Observation.Risk("I cannot verify the target", Set.of(), null);
        boolean unstable = !placing && unstable(bot, pos);
        boolean spike = unstable && LocalSafety.hanging(bot, pos);
        var threatened = new HashSet<UUID>();
        var danger = placing ? cell.inflate(1, 0, 1) : cell.expandTowards(0, 1, 0);
        boolean blocked = (placing ? cell : danger).intersects(bot.getBoundingBox());
        var nearby = cell.inflate(3);
        // A spike already vetoes the break. Only its warning depends on who the companion can see.
        var players = spike ? LocalSafety.nearby(bot)
                : level.getEntitiesOfClass(ServerPlayer.class, cell.inflate(3, LocalSafety.COLUMN, 3),
                        p -> p != bot && p.isAlive() && !p.isSpectator());
        for (var player : players) {
            var body = player.getBoundingBox();
            var motion = LocalSafety.motion(player);
            var swept = body.expandTowards(motion);
            boolean nearbyFall = unstable && !spike && nearby.intersects(body);
            boolean inDanger = danger.intersects(swept);
            boolean below = spike && LocalSafety.belowSpike(player, pos, swept);
            if (!nearbyFall && !inDanger && !below && !LocalSafety.exposed(player, pos, placing)) continue;
            blocked = true;
            // Keep the conservative veto. Only warn for a path that actually crosses the affected column.
            if (!nearbyFall && !LocalSafety.diagonalOverlap(body, motion, inDanger ? danger : cell)) continue;
            if (spike || LocalSafety.visible(bot, player)) threatened.add(player.getUUID());
        }
        String reason = spike ? HANGING_SPIKE : unstable ? "a block or liquid could fall" : !blocked ? ""
                : placing ? "the placement could block an exit" : "the footing could give way";
        return new Observation.Risk(reason, threatened, null);
    }

    private boolean safeChange(Ticket ticket, BlockPos pos, String effect) {
        var id = ticket.bot();
        var slot = sessions.task(id).orElse(null);
        var bot = sessions.body(id).orElse(null);
        var owner = sessions.owner(id).orElse(null);
        if (slot == null || bot == null || owner == null) return false;
        var risk = changeRisk(bot, pos, effect.equals("place"));
        var view = new Observation(bot.position(), owner.position(), 0, 0, Map.of(), risk);
        var decision = LawPolicy.decide(view, new Step(effect, "", 1), slot.isCurrent(ticket), slot.held());
        if (decision.allowed()) return sessions.task(id).orElse(null) == slot;
        refuse(id, decision);
        return false;
    }

    private void refuse(BotId id, LawPolicy.Decision decision) {
        var bot = sessions.body(id).orElse(null);
        var owner = sessions.owner(id).orElse(null);
        if (bot == null || owner == null) return;
        interrupt(id, decision.reason());
        for (var uuid : decision.warn()) warnBystander(bot, owner, uuid, decision.reason());
    }

    private void warnAffected(ServerPlayer bot, ServerPlayer owner, TargetLock.Obstruction risk) {
        risk.warnings().forEach((uuid, reason) -> warnBystander(bot, owner, uuid, reason));
    }

    private void warnBystander(ServerPlayer bot, ServerPlayer owner, UUID uuid, String reason) {
        var player = bot.level().getServer().getPlayerList().getPlayer(uuid);
        if (player != null && player != owner && LocalSafety.visible(bot, player) && firstWarning(player, reason))
            player.sendSystemMessage(Component.literal("Watch out! " + reason + "."));
    }

    /** The caller retires the exact active or paused order and reports progress only to its owner. */
    public String miningHazard(BotId id, TargetLock target, int done) {
        var bot = sessions.body(id).orElse(null);
        var owner = sessions.owner(id).orElse(null);
        if (bot == null || owner == null) return "the companion is unavailable";
        var risk = target.miningRisk(bot, done);
        if (risk == null) return null;
        warnAffected(bot, owner, risk);
        return risk.reason();
    }

    public boolean allowRemaining(Ticket ticket, TargetLock target, int done) {
        var slot = sessions.task(ticket.bot()).orElse(null);
        if (slot == null || !slot.isCurrent(ticket)) return false;
        var reason = miningHazard(ticket.bot(), target, done);
        if (reason == null) return sessions.task(ticket.bot()).orElse(null) == slot;
        if (slot.isCurrent(ticket)) interrupt(ticket.bot(), reason);
        return false;
    }

    /** End the input without cancelling the route. A stale caller cannot release a replacement. */
    public void release(Ticket ticket) {
        var id = ticket.bot();
        var task = sessions.task(id).orElse(null);
        if (task == null || !task.isCurrent(ticket)) return;
        clear(id);
        sessions.body(id).ifPresent(ActionDriver::release);
    }

    /** Same-level move only. Input release can invoke callbacks, so verify the live actors afterwards. */
    public boolean catchUp(Ticket ticket, ServerPlayer bot, ServerPlayer owner, BlockPos feet) {
        var reservations = sessions.reservations();
        if (!WorldWatch.landing(bot, feet) || !reservations.enter(ticket, List.of(feet))) return false;
        try {
            if (!reservations.step(ticket, feet) || !WorldWatch.landing(bot, feet)
                    || !WorldWatch.together(bot, owner) || !sessions.canFollow(owner.getUUID())
                    || bot.distanceToSqr(owner) < 144
                    || bot.isPassenger() || bot.isVehicle() || bot.isSleeping()
                    || owner.isPassenger() || owner.isVehicle()
                    || sessions.owner(ticket.bot()).orElse(null) != owner
                    || sessions.body(ticket.bot()).orElse(null) != bot
                    || sessions.task(ticket.bot()).filter(slot -> slot.isCurrent(ticket)
                            && slot.continuousFollow() && !slot.held()).isEmpty()) return false;
            var target = Vec3.atBottomCenterOf(feet);
            if (target.distanceToSqr(owner.position()) > 16) return false;
            bot.teleportTo(target.x, target.y, target.z);
            bot.setDeltaMovement(Vec3.ZERO);
            bot.resetFallDistance();
            return true;
        } finally {
            reservations.leavePassage(ticket);
        }
    }

    public void tick(BotId id) {
        if (sessions.state(id) != SessionManager.State.ONLINE) return;
        monitor(id);
        var intent = held.get(id);
        if (intent == null) return;
        var bot = sessions.body(id).orElse(null);
        if (bot == null) return;
        // Input may have been armed before or after the previous entity tick. Consume it at most once.
        if (intent.action().equals("move") && bot.tickCount != intent.bodyTick()) {
            discardInput(id, intent, bot);
            return;
        }
        if (intent.edge() != null) checkBackstep(id, intent, bot);
        else if (!allow(intent.ticket(), intent.pos(), intent.action())) discardInput(id, intent, bot);
    }

    /** World edits and disconnects can occur after START_SERVER_TICK. Never extend the permit. */
    public void beforeInput(BotId id, ServerPlayer bot) {
        var escape = escapes.get(id);
        if (escape != null) {
            var slot = sessions.task(id).orElse(null);
            // commonTick increments the body clock immediately before Carpet's tick.
            if (escape.body() != bot || sessions.body(id).orElse(null) != bot
                    || sessions.owner(id).orElse(null) != escape.owner() || !WorldWatch.together(bot, escape.owner())
                    || slot == null || slot.held() || !slot.plan().isEmpty()
                    || bot.tickCount != escape.armedAt() + 1 || !bot.position().equals(escape.origin())
                    || !escape.step().safe(bot) || sessions.task(id).orElse(null) != slot) {
                if (escape.body() == bot) escapes.remove(id, escape);
                ActionDriver.release(bot);
            } else {
                ActionDriver.sidestep(bot, Vec3.atBottomCenterOf(escape.step().to()).subtract(bot.position()));
            }
            return;
        }
        var intent = held.get(id);
        if (intent == null) return;
        if (sessions.body(id).orElse(null) != bot) {
            ActionDriver.release(bot);
            return;
        }
        if (!intent.action().equals("move")) return;
        if (intent.edge() != null) checkBackstep(id, intent, bot);
        else if (allow(intent.ticket(), intent.pos(), intent.action())) {
            held.put(id, intent);
            if (bot.isSprinting() && !canSprint(intent.ticket(), bot, bot.getDirection())) bot.setSprinting(false);
        }
        else discardInput(id, intent, bot);
    }

    /** Additional clearance for a single guarded forward input. Recheck after late world edits. */
    public boolean canSprint(Ticket ticket, ServerPlayer bot, Direction along) {
        var slot = sessions.task(ticket.bot()).orElse(null);
        var owner = sessions.owner(ticket.bot()).orElse(null);
        if (slot == null || !slot.isCurrent(ticket) || !slot.plan().getFirst().action().equals("follow")
                || owner == null || !sessions.canFollow(owner.getUUID()) || owner.level() != bot.level()
                || bot.distanceToSqr(owner) <= 16 || !bot.onGround() || bot.isPassenger() || bot.isSwimming()
                || bot.getAbilities().flying || bot.isUsingItem() || bot.isShiftKeyDown()) return false;
        var level = bot.level();
        for (int i = 0; i <= 2; i++) {
            var feet = bot.blockPosition().relative(along, i);
            if (!WorldWatch.landing(bot, feet) || !level.isEmptyBlock(feet) || !level.isEmptyBlock(feet.above()))
                return false;
            for (int side = -1; side <= 1; side += 2) {
                var shoulder = feet.relative(along.getClockWise(), side);
                if (!support(bot, shoulder) || !level.isEmptyBlock(shoulder) || !level.isEmptyBlock(shoulder.above()))
                    return false;
            }
        }
        return true;
    }

    private void checkBackstep(BotId id, Intent intent, ServerPlayer bot) {
        if (bot.isShiftKeyDown() && allowBackstep(intent.ticket(), intent.pos(), intent.edge())) {
            held.put(id, intent);
            return;
        }
        discardInput(id, intent, bot);
        if (sessions.task(id).filter(slot -> slot.isCurrent(intent.ticket())).isPresent())
            interrupt(id, "the bridge step is no longer safe");
    }

    /** A failed renewal must disarm Carpet even if ticket access vanished during the check. */
    private void discardInput(BotId id, Intent intent, ServerPlayer bot) {
        if (held.get(id) != intent) return;
        held.remove(id);
        ActionDriver.release(bot);
    }

    private void clear(BotId id) { held.remove(id); }

    void forget(BotId id) {
        clear(id);
        escapes.remove(id);
        watches.remove(id);
        injuries.remove(id);
    }

    private void monitor(BotId id) {
        var bot = sessions.body(id).orElse(null);
        var owner = sessions.owner(id).orElse(null);
        var slot = sessions.task(id).orElse(null);
        if (bot == null || owner == null || slot == null || !bot.isAlive()) return;
        if (stopUnsafeWork(id, bot)) return;
        slot.pending().ifPresent(ticket -> {
            var risk = sessions.watch().obstruction(ticket, bot, owner);
            if (risk != null) {
                String reason = "I stopped checking because " + risk.reason() + ". Point again.";
                slot.reject(ticket, reason);
                warnAffected(bot, owner, risk);
                sessions.notifyOwner(id, owner, " · " + reason);
            }
        });
        String blockingDanger = null;
        for (var player : LocalSafety.nearby(bot)) {
            var danger = LocalSafety.danger(player);
            if (danger == null) continue;
            warn(id, player, danger, false);
            var motion = LocalSafety.motion(player);
            if (blockingDanger == null && motion.horizontalDistanceSqr() > 0.0004
                    && player.getBoundingBox().expandTowards(motion).intersects(bot.getBoundingBox()))
                blockingDanger = danger;
        }
        String danger = LocalSafety.danger(bot);
        if (danger != null) warn(id, bot, danger, false);
        alert(id); // Expire resolved incidents even without a display subscriber.
        var previous = escapes.remove(id);
        var escape = previous == null ? null : previous.step();
        if (previous != null) ActionDriver.release(bot);
        if (blockingDanger != null && slot.active().isPresent()) {
            // Releasing the active step also discards its live progress. Leave any separate request intact.
            var step = slot.plan().getFirst();
            int done = slot.outcome().completed();
            String progress = switch (step.action()) {
                case "bridge" -> " Placed " + done + " of " + step.count() + ".";
                case "deliver" -> " Tossed " + done + " of " + step.count() + ".";
                default -> sessions.runner().miningProgress(id);
            };
            clear(id);
            slot.yieldToPlayer();
            if (sessions.owner(id).orElse(null) != owner || sessions.task(id).orElse(null) != slot) return;
            sessions.notifyOwner(id, owner, " stopped to give way to a player facing "
                    + blockingDanger + "." + progress);
        }
        if (!WorldWatch.together(bot, owner) || slot.held() || !slot.plan().isEmpty()) return;
        if (escape == null && (blockingDanger != null || LocalSafety.hot(bot, bot.getBoundingBox()))) {
            for (var direction : Direction.Plane.HORIZONTAL) {
                var from = bot.blockPosition();
                var candidate = new Sidestep(from, from.relative(direction), bot.tickCount);
                if (candidate.safe(bot)) {
                    escape = candidate;
                    break;
                }
            }
        }
        if (escape == null || !escape.safe(bot)) return;
        var view = Observation.local(bot.position(), owner.position(), "", Set.of(), escape.to());
        var decision = LawPolicy.decide(view, new Step("escape", "", 0), true, slot.held());
        if (decision.allowed() && sessions.task(id).orElse(null) == slot) {
            var delta = Vec3.atBottomCenterOf(decision.landing().orElseThrow()).subtract(bot.position());
            ActionDriver.sidestep(bot, delta);
            escapes.put(id, new Escape(escape, bot, owner, bot.position(), bot.tickCount));
        }
    }

    /** A pinned, level, single-cell escape. Check the swept volume, both floors and stopping room every tick. */
    private record Sidestep(BlockPos from, BlockPos to, int started) {
        boolean safe(ServerPlayer bot) {
            var level = bot.level();
            var delta = Vec3.atBottomCenterOf(to).subtract(bot.position());
            if (bot.tickCount - started >= 24 || !bot.onGround() || bot.isPassenger() || bot.isSleeping()
                    || bot.isSprinting() || bot.isSwimming() || bot.getAbilities().flying || bot.getSpeed() > 0.11
                    || Math.abs(delta.y) > 1e-5 || delta.horizontalDistanceSqr() < 0.16 * 0.16
                    || bot.getDeltaMovement().horizontalDistanceSqr() > 0.08 * 0.08) return false;
            var swept = bot.getBoundingBox().expandTowards(delta);
            if (!WorldWatch.loaded(level, swept.expandTowards(0, -1, 0).expandTowards(0, 4, 0))
                    || !support(bot, to) || !level.noCollision(bot, swept) || occupied(bot, swept, entity -> true)
                    || LocalSafety.falling(bot, swept)) return false;
            for (var pos : BlockPos.betweenClosed(swept.deflate(1e-5))) {
                if (!level.getBlockState(pos).isAir() && !(pos.equals(from) && LocalSafety.hot(bot, new AABB(pos))))
                    return false;
            }
            for (var pos : BlockPos.betweenClosed(swept.move(0, -1, 0).deflate(1e-5))) {
                if (pos.getY() != from.getY() - 1) continue;
                if (!pos.equals(from.below()) && !pos.equals(to.below())) return false;
                var floor = level.getBlockState(pos);
                if (!floor.isCollisionShapeFullBlock(level, pos) || floor.getBlock().getFriction() > 0.6F) return false;
            }
            for (var player : level.getEntitiesOfClass(ServerPlayer.class, swept.inflate(1))) {
                if (player == bot || player.isSpectator()) continue;
                if (player.getBoundingBox().expandTowards(LocalSafety.motion(player))
                        .intersects(bot.getBoundingBox().move(delta))) return false;
            }
            return true;
        }
    }

    void interrupt(BotId id, String reason) {
        var owner = sessions.owner(id).orElse(null);
        var slot = sessions.task(id).orElse(null);
        if (owner == null || slot == null) return;
        var progress = sessions.runner().miningProgress(id);
        clear(id);
        slot.interrupt(reason);
        sessions.notifyOwner(id, owner, " stopped because " + reason + "." + progress);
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
        // On a one-block descent vanilla can still report ground contact one tick after crossing
        // the edge. Only allow centring directly above the verified landing, never over a gap.
        if (!support(bot, pos) || bot.onGround() && !support(bot, feet)
                && !feet.equals(pos.above())) return "the footing is unsafe";
        var delta = Vec3.atBottomCenterOf(pos).subtract(bot.position());
        var velocity = bot.getDeltaMovement();
        double remaining = delta.x * delta.x + delta.z * delta.z;
        // Do not add thrust when already centered or coasting past the waypoint on the next tick.
        if (remaining <= 0.005 * 0.005 || velocity.x * delta.x + velocity.z * delta.z >= remaining)
            return BLOCKED;
        var start = bot.getBoundingBox();
        double lift = bot.onGround() && delta.y > 0.6 ? 1.26 : delta.y;
        var swept = start.expandTowards(delta.x, lift, delta.z);
        if (!WorldWatch.loaded(level, swept)) return "I cannot verify the ground";
        if (hazard(bot, swept)) return "there is danger ahead";
        var vertical = delta.y > 0 ? start : start.move(delta.x, 0, delta.z);
        var horizontal = delta.y > 0 ? start.move(0, delta.y, 0) : start;
        if (!level.noCollision(bot, vertical.expandTowards(0, lift, 0))
                || !level.noCollision(bot, horizontal.expandTowards(delta.x, lift - delta.y, delta.z))
                || occupied(bot, swept, entity -> true)) return BLOCKED;
        return null;
    }

    private static boolean hazard(ServerPlayer bot, AABB box) {
        for (var pos : BlockPos.betweenClosed(box.deflate(1.0e-6))) {
            if (WorldWatch.hazardous(bot.level().getBlockState(pos))) return true;
        }
        return false;
    }

    private static String aim(ServerPlayer bot, BlockPos pos, BlockPos placement, Set<UUID> threatened) {
        boolean footing = placement == null ? support(bot, bot.blockPosition()) : contact(bot, pos);
        if (!bot.onGround() || !footing || hazard(bot, bot.getBoundingBox()))
            return "the footing is unsafe";
        var eye = bot.getEyePosition();
        var end = eye.add(bot.getLookAngle().scale(Math.min(5, bot.blockInteractionRange())));
        var level = bot.level();
        if (!WorldWatch.loaded(level, new AABB(eye, end))) return "I cannot verify the target";
        var hit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, bot));
        if (hit.getType() != HitResult.Type.BLOCK || !hit.getBlockPos().equals(pos)
                || WorldWatch.hazardous(level.getBlockState(pos))) return "the target is not clear";
        if (placement != null && !pos.relative(hit.getDirection()).equals(placement))
            return "the placement face changed";
        var point = hit.getLocation();
        var area = new AABB(eye, point).inflate(1);
        Predicate<Entity> inRay = entity -> {
            var box = entity.getBoundingBox().inflate(entity.getPickRadius());
            return box.contains(eye) || box.contains(point) || box.clip(eye, point).isPresent();
        };
        if (occupied(bot, area, inRay)) {
            for (var player : LocalSafety.nearby(bot))
                if (inRay.test(player)) threatened.add(player.getUUID());
            return "the line of sight is blocked";
        }
        return null;
    }

    static boolean occupied(ServerPlayer bot, AABB area, Predicate<Entity> intersects) {
        var found = new ArrayList<Entity>(1);
        bot.level().getEntities(EntityTypeTest.forClass(Entity.class), area,
                entity -> entity != bot && entity.isAlive() && !entity.isSpectator()
                        && (entity instanceof ServerPlayer || entity.isPickable()) && intersects.test(entity),
                found, 1);
        return !found.isEmpty();
    }
}
