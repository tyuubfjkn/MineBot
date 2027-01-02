package dev.minebot.skill;

import dev.minebot.bot.SessionManager;
import dev.minebot.carpet.ActionDriver;
import dev.minebot.nav.FollowTask;
import dev.minebot.task.Outcome;
import dev.minebot.task.Outcome.State;
import dev.minebot.task.TaskSlot;
import dev.minebot.task.Ticket;
import dev.minebot.world.TargetLock;
import dev.minebot.world.WorldWatch;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** One plan. Only an actual vanilla removal advances the index into the original vein. */
public final class MineIron {
    private static final String ADVENTURE_PICK = "Adventure mode requires a pickaxe with CanBreak permission for this ore";
    private final SessionManager sessions;
    private final FollowTask movement;
    // Neither reaching the stance nor a stock increase proves we collected a particular drop.
    private final MiningDrops drops;
    private boolean warned;
    private final Set<BlockPos> failedStances = new HashSet<>();
    private BlockPos stance;
    private BlockPos pickup;
    private int brokenAt;
    private ItemStack tool;

    public MineIron(SessionManager sessions, FollowTask movement, MiningDrops drops) {
        this.drops = drops;
        this.sessions = sessions;
        this.movement = movement;
    }

    public boolean claim(Ticket t, TargetLock target, int done) {
        var vein = target.positions();
        return sessions.reservations().claimAll(t, vein.subList(done, vein.size()));
    }

    public Outcome tick(Ticket t, TargetLock target, int limit) {
        var slot = sessions.task(t.bot()).orElse(null);
        if (slot == null || !slot.isCurrent(t) || !slot.plan().getFirst().action().equals("mine_iron")
                || limit < 1 || limit > 8 || limit != slot.plan().getFirst().count())
            return new Outcome(State.CANCELLED, "stale mining request", 0);
        var bot = sessions.requireBody(t.bot());
        var owner = sessions.requireOwner(t.bot());
        int done = slot.outcome().completed();
        if (!sessions.guard().allowRemaining(t, target, done)) return slot.outcome();
        if (pickup != null) {
            var walked = movement.walkTo(t, owner, pickup);
            if (walked.state() == State.BLOCKED) return finish(slot, t, State.BLOCKED, "Cannot reach the drops");
            if (walked.state() != State.DONE || bot.tickCount - brokenAt < 15) return slot.outcome();
            pickup = null;
        }
        if (done == Math.min(target.positions().size(), limit))
            return finish(slot, t, State.DONE, "Mining finished");
        var pos = target.positions().get(done);
        if (!target.valid(t, pos) || !remainingValid(target, done + 1, limit))
            return finish(slot, t, State.BLOCKED, "The original ore changed or is protected");
        var ore = bot.level().getBlockState(pos);
        var choice = MiningTool.choose(bot, pos, ore, drops.ledger.reserved());
        if (choice.adventureDenied()) return finish(slot, t, State.BLOCKED, ADVENTURE_PICK);
        if (!choice.gaps().isEmpty()) return pause(slot, t, bot, owner, target, pos, done);
        if (!sessions.reservations().owns(t, pos))
            return finish(slot, t, State.BLOCKED, "Lost the mining reservation");
        if (!sessions.reservations().turn(t)) return slot.outcome();
        if (tool == null) {
            if (stance == null && !clear(bot, bot.getEyePosition(), pos)) stance = approach(bot, pos);
            if (stance != null) {
                var walked = movement.walkTo(t, owner, stance);
                if (walked.state() == State.BLOCKED) {
                    if (!slot.isCurrent(t)) return slot.outcome();
                    failedStances.add(stance);
                    stance = null;
                    // Retry only a genuine route failure. Next tick repeats every live check.
                    if (failedStances.size() < 4 && sessions.guard().safeToResume(t.bot())
                            && target.valid(t, pos) && remainingValid(target, done + 1, limit)
                            && approach(bot, pos) != null) return slot.outcome();
                    return finish(slot, t, State.BLOCKED, "No safe mining route");
                }
                if (walked.state() != State.DONE) return slot.outcome();
                stance = null;
            }
            if (!slot.isCurrent(t)) return slot.outcome();
            if (!clear(bot, bot.getEyePosition(), pos)) return finish(slot, t, State.BLOCKED, "No clear mining stance");
            choice.equip(bot);
            bot.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(pos));
            tool = bot.getMainHandItem().copy();
        }
        var driver = new ActionDriver(t, bot, pos, () -> sessions.reservations().owns(t, pos)
                && target.valid(t, pos) && remainingValid(target, done + 1, limit)
                && sessions.guard().allowRemaining(t, target, done)
                && sessions.guard().allowEffect(t, pos, pos, "break")
                && sessions.guard().safeToResume(t.bot())
                && ItemStack.matches(tool, bot.getMainHandItem())
                && MiningTool.equipped(bot, pos, ore, drops.ledger.reserved()));
        if (drops.dig(driver, bot, pos, tool, ore)) {
            slot.action(t);
            if (!slot.progress(t, done + 1)) return slot.outcome();
            sessions.effect(t, pos, false);
            sessions.guard().release(t);
            tool = null;
            failedStances.clear();
            if (bot.isCreative()) return slot.outcome();
            brokenAt = bot.tickCount;
            pickup = landing(bot, pos);
            if (pickup == null && !warned && slot.isCurrent(t)) {
                warned = true;
                sessions.notifyOwner(t.bot(), owner, " · No safe footing at the ore. I'm keeping inventory space for the drops.");
            }
        } else if (slot.isCurrent(t)) {
            if (driver.inProgress()) slot.action(t);
            if (!target.valid(t, pos) || !remainingValid(target, done + 1, limit))
                return finish(slot, t, State.BLOCKED, "The original ore changed");
            if (!MiningTool.choose(bot, pos, ore, drops.ledger.reserved()).gaps().isEmpty())
                return pause(slot, t, bot, owner, target, pos, done);
            if (!ItemStack.matches(tool, bot.getMainHandItem()) || !driver.inProgress())
                return finish(slot, t, State.BLOCKED, "The mining interaction was refused");
        }
        return slot.outcome();
    }

    private static boolean remainingValid(TargetLock target, int start, int limit) {
        var vein = target.positions();
        for (int i = start; i < Math.min(vein.size(), limit); i++)
            if (!target.valid(vein.get(i))) return false;
        return true;
    }

    private Outcome pause(TaskSlot slot, Ticket t, ServerPlayer bot, ServerPlayer owner, TargetLock target,
                          BlockPos pos, int done) {
        tool = null;
        stance = null;
        var ore = bot.level().getBlockState(pos);
        int limit = slot.plan().getFirst().count();
        slot.pauseWithReason(t, owner.getUUID(), done, left -> MiningTool.choose(bot, pos, ore, drops.ledger.reserved()).gaps(),
                () -> {
                    if (!remainingValid(target, done, limit))
                        return "the original ore changed or is protected." + progress(slot);
                    var cause = sessions.guard().miningHazard(t.bot(), target, done);
                    if (cause == null && !sessions.guard().safeToResume(t.bot())) cause = "it is unsafe to mine";
                    if (cause == null && MiningTool.choose(bot, pos, ore, drops.ledger.reserved()).adventureDenied())
                        cause = ADVENTURE_PICK;
                    return cause == null ? null : cause + "." + progress(slot);
                }, reason -> sessions.pauseReceipt(t, slot, owner, reason)
                        .ifPresent(message -> owner.sendSystemMessage(Component.literal(message))));
        return slot.outcome();
    }

    private Outcome finish(TaskSlot slot, Ticket t, State state, String reason) {
        var owner = sessions.owner(t.bot()).orElse(null);
        if (!slot.isCurrent(t)) return slot.outcome();
        var message = reason + "." + progress(slot);
        if (slot.finish(t, state, message)) tell(t, owner, message);
        return slot.outcome();
    }

    /** Snapshot before retiring the active step, including when a guard interrupts between ticks. */
    public String progress(TaskSlot slot) {
        var ticket = slot.active().orElse(null);
        if (ticket == null || !drops.ledger.sameOrder(ticket)
                || !slot.plan().getFirst().action().equals("mine_iron")) return "";
        var bot = sessions.body(ticket.bot()).orElse(null);
        if (bot == null) return "";
        drops.verify(bot);
        return " Mined " + slot.outcome().completed() + " of " + slot.plan().getFirst().count() + "."
                + (drops.ledger.frozen() ? " Pickup count unverified."
                        : " Collected " + Deliver.quantity(drops.ledger.total()) + ".");
    }

    private void tell(Ticket t, ServerPlayer owner, String message) {
        sessions.notifyOwner(t.bot(), owner, " · " + message);
    }

    private static boolean clear(ServerPlayer bot, Vec3 eye, BlockPos pos) {
        var center = Vec3.atCenterOf(pos);
        double reach = Math.min(5, bot.blockInteractionRange());
        if (eye.distanceToSqr(center) > reach * reach || !WorldWatch.loaded(bot.level(), new AABB(eye, center)))
            return false;
        var hit = bot.level().clip(new ClipContext(eye, center, ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, bot));
        return hit.getType() == HitResult.Type.BLOCK && pos.equals(hit.getBlockPos());
    }

    private BlockPos approach(ServerPlayer bot, BlockPos pos) {
        BlockPos best = null;
        for (var direction : Direction.Plane.HORIZONTAL) {
            var feet = landing(bot, pos.relative(direction));
            if (feet != null && !failedStances.contains(feet)
                    && clear(bot, Vec3.atBottomCenterOf(feet).add(0, bot.getEyeHeight(), 0), pos)
                    && (best == null || feet.distSqr(bot.blockPosition()) < best.distSqr(bot.blockPosition())))
                best = feet;
        }
        return best;
    }

    private static BlockPos landing(ServerPlayer bot, BlockPos pos) {
        var level = bot.level();
        if (!WorldWatch.loaded(level, new AABB(pos).inflate(0, 3, 0))) return null;
        for (int dy = 0; dy <= 2; dy++) {
            var feet = pos.below(dy);
            if (!level.isEmptyBlock(feet) || !level.isEmptyBlock(feet.above())) return null;
            if (level.getBlockState(feet.below()).isFaceSturdy(level, feet.below(), Direction.UP)) return feet;
        }
        return null;
    }
}
