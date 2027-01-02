package dev.minebot.skill;

import dev.minebot.bot.SessionManager;
import dev.minebot.carpet.ActionDriver;
import dev.minebot.nav.FollowTask;
import dev.minebot.survival.LawPolicy;
import dev.minebot.survival.Needs;
import dev.minebot.task.Outcome;
import dev.minebot.task.Outcome.State;
import dev.minebot.task.Ticket;
import dev.minebot.world.Observation;
import dev.minebot.world.TargetLock;
import dev.minebot.world.WorldWatch;
import java.util.List;
import java.util.UUID;
import java.util.function.LongSupplier;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.pattern.BlockInWorld;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** One fixed line, including its original lip. Only a confirmed ticket can advance the body. */
public final class Bridge {
    private final SessionManager sessions;
    private final FollowTask movement;
    private final TargetLock target;
    private final List<BlockPos> line;
    private final Direction direction;
    private final LongSupplier millis;
    private BridgePreview waiting;
    private Ticket confirmed;
    private int completed;
    private boolean atEdge;
    private int steps;

    public Bridge(SessionManager sessions, FollowTask movement, TargetLock target, LongSupplier millis) {
        this.sessions = sessions;
        this.movement = movement;
        this.target = target;
        this.millis = millis;
        line = target.positions();
        direction = Direction.getNearest(line.get(1).subtract(line.getFirst()), null);
    }

    public BridgePreview preview(Ticket t, Observation view, int length) {
        var slot = sessions.requireTask(t.bot());
        var owner = sessions.requireOwner(t.bot());
        var bot = sessions.requireBody(t.bot());
        boolean active = slot.active().filter(t::equals).isPresent();
        if (!active || length != line.size() - 1 || !site(t, bot)
                || !LawPolicy.decide(view, slot.plan().getFirst(), active, slot.held()).allowed()) {
            if (active) slot.interrupt("the bridge site is unsafe");
            throw new IllegalArgumentException("Check the solid edge, empty span and work area.");
        }
        if (slot.isCurrent(t)) {
            if (pause(t, bot, true)) return null;
            if (!slot.awaitConfirmation(t)) throw new IllegalArgumentException("Bridge cancelled.");
        }
        if (slot.outcome().state() != State.AWAIT_CONFIRM)
            throw new IllegalArgumentException("Bridge cancelled.");
        waiting = new BridgePreview(owner.getUUID(), t, line.get(completed + 1), line.getLast(),
                direction, length - completed, millis.getAsLong());
        return waiting;
    }

    public boolean confirm(UUID owner, Ticket t) {
        if (waiting == null || !waiting.owner().equals(owner) || !waiting.ticket().equals(t)) return false;
        var slot = sessions.task(t.bot()).orElse(null);
        if (slot == null || slot.active().filter(t::equals).isEmpty()) return false;
        var bot = sessions.requireBody(t.bot());
        var preview = waiting;
        waiting = null;
        boolean valid = site(t, bot);
        long now = millis.getAsLong();
        if (preview.expired(now)) {
            slot.timeout(t, "bridge preview expired or changed");
            return false;
        }
        if (!valid || !preview.confirm(slot, owner, t, now)) {
            slot.interrupt("bridge preview expired or changed");
            return false;
        }
        if (pause(t, bot, true)) return false;
        if (!sessions.reservations().claimAll(t, line.subList(completed, line.size()))) {
            slot.interrupt("another companion has reserved this bridge");
            return false;
        }
        confirmed = t;
        return true;
    }

    public Outcome tick(Ticket t) {
        var slot = sessions.requireTask(t.bot());
        if (slot.active().filter(t::equals).isEmpty()) return slot.outcome();
        var bot = sessions.requireBody(t.bot());
        if (waiting != null) {
            boolean expired = waiting.expired(millis.getAsLong());
            if (expired || !site(t, bot)) {
                if (expired) slot.timeout(t, "bridge preview expired or changed");
                else slot.interrupt("bridge preview expired or changed");
                tell(t, "Bridge preview expired or changed. Request a new preview.");
            }
            return slot.outcome();
        }
        if (!t.equals(confirmed) || !slot.isCurrent(t)) return slot.outcome();
        if (!sessions.reservations().owns(t, line.get(completed + 1)) || !site(t, bot))
            return end(t, State.BLOCKED, "Bridge site changed or unsafe");
        if (pause(t, bot, false)) return slot.outcome();
        var floor = line.get(completed);
        var cell = line.get(completed + 1);
        // Avoid approaching a ledge with an unusable stack. Re-evaluate for every
        // support block, then let the vanilla interaction check the live hand again.
        int material = materialSlot(bot, cell);
        if (material < 0)
            return end(t, State.BLOCKED, "Adventure mode needs cobblestone allowed on this support block");
        if (!atEdge) {
            var result = movement.walkTo(t, sessions.requireOwner(t.bot()), floor.above());
            if (!slot.isCurrent(t)) return slot.outcome();
            if (result.state() == State.BLOCKED) return end(t, State.BLOCKED, result.reason());
            if (result.state() != State.DONE || bot.getDeltaMovement().horizontalDistance() > 0.005)
                return slot.outcome();
            atEdge = true;
        }
        if (!stance(bot, floor) || ++steps > 45) return end(t, State.BLOCKED, "Unsafe bridge stance");
        // Brake as soon as the eye can see the vertical side. Leave room for vanilla inertia even on stop.
        double overhang = bot.position().subtract(Vec3.atCenterOf(floor)).dot(direction.getUnitVec3()) - 0.5;
        boolean move = overhang < 0.005;
        if (move || bot.getDeltaMovement().horizontalDistance() > 0.003 || !bot.isCrouching()) {
            if (!sessions.guard().allowBackstep(t, floor, () -> stance(bot, floor) && site(t, bot)))
                return end(t, State.BLOCKED, "Unsafe bridge step");
            ActionDriver.backstep(bot, direction, move);
            slot.action(t);
            return slot.outcome();
        }
        ActionDriver.backstep(bot, direction, false);
        slot.action(t);
        bot.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(floor).relative(direction, 0.5).add(0, 0.05, 0));
        int before = stock(bot);
        equip(bot, material);
        if (!ActionDriver.place(t, bot, cell, () -> slot.isCurrent(t)
                && t.equals(confirmed) && sessions.reservations().owns(t, cell)
                && stance(bot, floor) && bot.isCrouching() && stock(bot) == before
                && sessions.guard().allowEffect(t, floor, cell, "place") && site(t, bot))) {
            if (slot.isCurrent(t) && site(t, bot) && pause(t, bot, false)) return slot.outcome();
            return end(t, State.BLOCKED, "Bridge placement cancelled");
        }
        if (!slot.isCurrent(t)) return slot.outcome();
        if (!target.validBridge(completed + 1) || !bot.level().getBlockState(cell).is(Blocks.COBBLESTONE)
                || stock(bot) != before - 1) return end(t, State.FAILED, "Could not verify placement");
        if (slot.progress(t, ++completed)) sessions.effect(t, cell, true);
        steps = 0;
        sessions.guard().release(t);
        if (completed == line.size() - 1) return end(t, State.DONE, "Bridge complete");
        return slot.outcome();
    }

    private boolean pause(Ticket t, ServerPlayer bot, boolean commandReply) {
        if (stock(bot) >= line.size() - 1 - completed) return false;
        confirmed = null;
        // At the lip blockPosition().below() can be air. Resume only from the same proven
        // contact, without asking ordinary navigation to walk from an unsupported cell.
        atEdge = atEdge && stance(bot, line.get(completed));
        steps = 0;
        var slot = sessions.requireTask(t.bot());
        var owner = sessions.requireOwner(t.bot());
        boolean paused = slot.pauseWithReason(t, owner.getUUID(), completed, left -> Needs.bridge(left, stock(bot)), () -> {
            if (site(t, bot)) return null;
            var cause = target.occupied(bot, completed) ? "the bridge site is occupied" : "the bridge site changed or is unsafe";
            return cause + ". Placed " + completed + " of " + (line.size() - 1) + ".";
        }, reason -> sessions.pauseReceipt(t, slot, owner, reason).ifPresent(message -> {
            // Preview and confirm already have a private reply channel.
            if (commandReply) throw new IllegalArgumentException(message);
            owner.sendSystemMessage(Component.literal(message));
        }));
        if (!paused && slot.isCurrent(t)) end(t, State.BLOCKED, "Bridge supplies unavailable");
        return true;
    }

    private boolean stance(ServerPlayer bot, BlockPos floor) {
        var delta = bot.position().subtract(Vec3.atCenterOf(floor));
        double forward = delta.dot(direction.getUnitVec3());
        return bot.onGround() && !bot.isSprinting() && !bot.isUsingItem() && !bot.isPassenger() && !bot.isSleeping()
                && !bot.getAbilities().flying && bot.getSpeed() <= 0.11
                && bot.getAttributeValue(Attributes.SNEAKING_SPEED) <= 0.31
                && Math.abs(delta.y - 0.5) < 1e-5 && forward >= -0.5 && forward < 0.70
                && Math.abs(delta.dot(direction.getClockWise().getUnitVec3())) < 0.22
                && bot.getDeltaMovement().horizontalDistance() <= 0.045;
    }

    /** The locked blocks cannot change before confirmation. Occupants and supplies can. */
    public static boolean validStructure(ServerLevel level, TargetLock target, int completed) {
        return validStructure(level, target.positions(), completed);
    }

    public static boolean validStructure(ServerLevel level, List<BlockPos> line, int completed) {
        if (line.size() < 2 || !WorldWatch.loaded(level, new AABB(line.getFirst()).minmax(new AABB(line.getLast()))))
            return false;
        var base = level.getBlockState(line.getFirst());
        if (!(base.is(Blocks.STONE) || base.is(Blocks.COBBLESTONE) || base.is(Blocks.DIRT)
                || base.is(Blocks.GRASS_BLOCK) || base.is(Blocks.DEEPSLATE) || base.is(Blocks.STONE_BRICKS)))
            return false;
        for (int i = 1; i < line.size(); i++) {
            var state = level.getBlockState(line.get(i));
            if (i <= completed ? !state.is(Blocks.COBBLESTONE) : !state.isAir()) return false;
        }
        return true;
    }

    private boolean site(Ticket t, ServerPlayer bot) {
        if (!sessions.guard().safeToResume(t.bot()) || !target.validBridge(completed)
                || target.occupied(bot, completed)) return false;
        return safeSite(bot, target, completed);
    }

    public static boolean safeSite(ServerPlayer bot, TargetLock target, int completed) {
        var line = target.positions();
        var level = bot.level();
        var area = new AABB(line.getFirst()).minmax(new AABB(line.getLast())).expandTowards(0, 5, 0);
        if (!WorldWatch.loaded(level, area.inflate(1)) || !validStructure(level, target, completed)
                || !level.getEntitiesOfClass(FallingBlockEntity.class, area).isEmpty()) return false;
        for (var pos : line) {
            if (!level.getBlockState(pos.above()).isAir() || !level.getBlockState(pos.above(2)).isAir()
                    || level.getBlockState(pos.above(3)).getBlock() instanceof FallingBlock) return false;
            for (var side : Direction.values())
                if (!level.getFluidState(pos.relative(side)).isEmpty()) return false;
        }
        return level.getEntities(bot, area, e -> e.isAlive() && !e.isSpectator()
                && (e instanceof ServerPlayer || e.isPickable())).isEmpty();
    }

    public static int stock(ServerPlayer bot) {
        int count = 0;
        for (var stack : bot.getInventory().getNonEquipmentItems())
            if (stack.is(Items.COBBLESTONE)) count += stack.getCount();
        return count;
    }

    private int materialSlot(ServerPlayer bot, BlockPos cell) {
        var inv = bot.getInventory();
        // Only the original lip can differ from cobblestone. Prefer a stack
        // restricted to that lip so the next span can use the flexible blocks.
        // The projected state ranks legal stacks only. It never permits a placement.
        BlockInWorld nextSupport = !bot.mayBuild() && completed == 0 && line.size() > 2
                ? new BlockInWorld(bot.level(), cell, false) {
                    @Override public BlockState getState() { return Blocks.COBBLESTONE.defaultBlockState(); }
                } : null;
        int fallback = -1;
        var items = inv.getNonEquipmentItems();
        for (int i = 0; i < items.size(); i++) {
            int index = (inv.getSelectedSlot() + i) % items.size();
            var stack = items.get(index);
            if (!stack.is(Items.COBBLESTONE) || !bot.mayUseItemAt(cell, direction, stack)) continue;
            if (nextSupport == null || !stack.canPlaceOnBlockInAdventureMode(nextSupport)) return index;
            if (fallback < 0) fallback = index;
        }
        return fallback;
    }

    private static void equip(ServerPlayer bot, int slot) {
        var inv = bot.getInventory();
        if (slot == inv.getSelectedSlot()) return;
        if (Inventory.isHotbarSlot(slot)) inv.setSelectedSlot(slot);
        else inv.pickSlot(slot);
    }

    private Outcome end(Ticket t, State state, String reason) {
        var slot = sessions.task(t.bot()).orElse(null);
        if (slot == null) return new Outcome(State.CANCELLED, "unavailable", completed);
        if (slot.finish(t, state, reason)) tell(t, reason + ". Placed " + completed + " of " + (line.size() - 1) + ".");
        return slot.outcome();
    }

    private void tell(Ticket t, String message) {
        sessions.owner(t.bot()).ifPresent(owner -> sessions.notifyOwner(t.bot(), owner, " · " + message));
    }
}
