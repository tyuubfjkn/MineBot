package dev.minebot.carpet;

import carpet.fakes.ServerPlayerInterface;
import carpet.helpers.EntityPlayerActionPack.Action;
import carpet.helpers.EntityPlayerActionPack.ActionType;
import dev.minebot.bot.SurvivalRestore;
import dev.minebot.compat.WorldApi;
import dev.minebot.task.Ticket;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

public final class ActionDriver {
    public interface DigCancellation {
        void minebot$cancelDig();
        int minebot$digTicks(BlockPos pos);
    }

    /** A single START or STOP invocation. Never reusable by a nested callback or a later tick. */
    private static final ScopedValue<ActionDriver> DIG = ScopedValue.newInstance();
    private final Ticket ticket;
    private final ServerPlayer player;
    private final BlockPos target;
    private final BooleanSupplier check;
    private boolean entered;
    private boolean removed;
    private boolean inProgress;

    public ActionDriver(Ticket ticket, ServerPlayer player, BlockPos target, BooleanSupplier check) {
        this.ticket = ticket;
        this.player = player;
        this.target = target;
        this.check = check;
    }

    private static ActionDriver current(ServerPlayer bot) {
        return DIG.isBound() && DIG.get().player == bot ? DIG.get() : null;
    }

    public static boolean enterDestroy(ServerPlayer bot, BlockPos pos) {
        var dig = current(bot);
        if (dig == null) return !SurvivalRestore.managed(bot);
        if (dig.entered || !dig.target.equals(pos)) return false;
        dig.entered = true;
        return dig.check.getAsBoolean();
    }

    public static boolean beforeRemoval(ServerPlayer bot, BlockPos pos) {
        var dig = current(bot);
        return dig == null ? !SurvivalRestore.managed(bot)
                : dig.entered && dig.target.equals(pos) && dig.check.getAsBoolean();
    }

    public static void removed(ServerPlayer bot, BlockPos pos) {
        var dig = current(bot);
        if (dig != null && dig.entered && dig.target.equals(pos)) dig.removed = true;
    }

    /** Valid only synchronously inside the successful survival destroy call, including playerDestroy. */
    public static Ticket authorizedDrop(ServerPlayer bot, BlockPos pos) {
        var dig = current(bot);
        return dig != null && dig.removed && dig.target.equals(pos) ? dig.ticket : null;
    }

    public boolean inProgress() { return inProgress; }

    public boolean breakOre(ServerPlayer bot, BlockPos pos) {
        if (!bot.level().getServer().isSameThread() || player != bot || !target.equals(pos)
                || !ticket.bot().equals(SurvivalRestore.managedId(bot)) || DIG.isBound()
                || entered || !check.getAsBoolean()) return false;
        var state = bot.level().getBlockState(pos);
        int ticks = ((DigCancellation) bot.gameMode).minebot$digTicks(pos);
        WorldApi.swing(bot);
        if (ticks > 0 && state.getDestroyProgress(bot, bot.level(), pos) * ticks < 1) {
            inProgress = true;
            return false;
        }
        var hit = bot.pick(Math.min(5, bot.blockInteractionRange()), 1, true);
        if (!(hit instanceof BlockHitResult block) || hit.getType() != HitResult.Type.BLOCK
                || !pos.equals(block.getBlockPos()) || !check.getAsBoolean()) return false;
        var action = ticks == 0 ? ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK
                : ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK;
        ScopedValue.where(DIG, this).run(() -> bot.gameMode.handleBlockBreakAction(
                pos, action, block.getDirection(), bot.level().getMaxY(), 0));
        inProgress = ticks == 0 && !entered && ((DigCancellation) bot.gameMode).minebot$digTicks(pos) > 0;
        return removed;
    }

    /** One guarded walking input. Do not cancel vanilla momentum or apply a velocity. */
    public static void sidestep(ServerPlayer bot, Vec3 delta) {
        walk(bot, delta, 0.4F, false);
    }

    public static void walk(ServerPlayer bot, Vec3 delta, float forward, boolean jump) {
        walk(bot, delta, forward, jump, false);
    }

    public static void walk(ServerPlayer bot, Vec3 delta, float forward, boolean jump, boolean sprint) {
        if (!bot.level().getServer().isSameThread()) throw new IllegalStateException("Server thread required");
        if (!SurvivalRestore.managed(bot)) return;
        bot.setSprinting(sprint && forward > 0 && !jump && bot.onGround());
        var yaw = (float) Math.toDegrees(Math.atan2(-delta.x, delta.z));
        var pack = ((ServerPlayerInterface) bot).getActionPack();
        pack.look(yaw, 0).setForward(forward);
        if (jump && bot.onGround()) pack.start(ActionType.JUMP, Action.once());
    }

    public static void backstep(ServerPlayer bot, Direction direction, boolean move) {
        if (!bot.level().getServer().isSameThread()) throw new IllegalStateException("Server thread required");
        if (!SurvivalRestore.managed(bot)) return;
        var pack = ((ServerPlayerInterface) bot).getActionPack();
        pack.look(direction.getOpposite().toYRot(), 0).setSneaking(true).setForward(move ? -1 : 0);
        if (!move) bot.zza = 0;
    }

    /** One call through Fabric and vanilla. Never schedule Carpet USE, which could hit another target. */
    private static final ScopedValue<Placement> PLACE = ScopedValue.newInstance();

    private static final class Placement {
        final ServerPlayer bot;
        final BlockHitResult hit;
        final BlockPos cell;
        final ItemStack hand;
        final int count;
        final BooleanSupplier check;
        boolean entered, passed, used;

        Placement(ServerPlayer bot, BlockHitResult hit, BlockPos cell, BooleanSupplier check) {
            this.bot = bot;
            this.hit = hit;
            this.cell = cell;
            this.hand = bot.getMainHandItem();
            this.count = hand.getCount();
            this.check = check;
        }

        boolean valid() {
            return bot.getMainHandItem() == hand && hand.is(Items.COBBLESTONE) && hand.getCount() == count
                    && bot.isShiftKeyDown() && bot.isSecondaryUseActive() && check.getAsBoolean()
                    && cell.equals(new BlockPlaceContext(bot, InteractionHand.MAIN_HAND, hand, hit).getClickedPos())
                    && bot.mayUseItemAt(cell, hit.getDirection(), hand);
        }
    }

    public static boolean place(Ticket ticket, ServerPlayer bot, BlockPos cell, BooleanSupplier check) {
        if (!bot.level().getServer().isSameThread() || !ticket.bot().equals(SurvivalRestore.managedId(bot))
                || PLACE.isBound() || !check.getAsBoolean()) return false;
        var ray = bot.pick(Math.min(4.5, bot.blockInteractionRange()), 1, true);
        if (!(ray instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK
                || !hit.getBlockPos().relative(hit.getDirection()).equals(cell)) return false;
        var permit = new Placement(bot, hit, cell, check);
        if (!permit.valid()) return false;
        boolean creative = bot.isCreative();
        var result = ScopedValue.where(PLACE, permit).call(() -> bot.gameMode.useItemOn(
                bot, bot.level(), permit.hand, InteractionHand.MAIN_HAND, hit));
        // Vanilla restores creative stack size after use. Charge only the verified placement,
        // never an attempted interaction, a changed stack, or a placement already charged by a mod.
        if (creative && permit.used && result.consumesAction() && permit.hand == bot.getMainHandItem()
                && permit.hand.is(Items.COBBLESTONE) && permit.hand.getCount() == permit.count
                && bot.level().getBlockState(cell).is(Blocks.COBBLESTONE)) permit.hand.shrink(1);
        return permit.used && result.consumesAction() && permit.hand.getCount() == permit.count - 1;
    }

    public static boolean enterUse(ServerPlayer bot, ItemStack stack, InteractionHand hand, BlockHitResult hit) {
        var p = PLACE.isBound() ? PLACE.get() : null;
        if (p == null || bot != p.bot) return !SurvivalRestore.managed(bot);
        if (p.entered || hand != InteractionHand.MAIN_HAND || stack != p.hand || hit != p.hit) return false;
        p.entered = true;
        return p.valid();
    }

    public static boolean afterCallbacks(ServerPlayer bot) {
        var p = PLACE.isBound() ? PLACE.get() : null;
        if (p == null || bot != p.bot) return !SurvivalRestore.managed(bot);
        if (!p.entered || p.passed || !p.valid()) return false;
        p.passed = true;
        return true;
    }

    public static boolean beforePlacement(ServerPlayer bot, BlockPlaceContext context, BlockState state) {
        var p = PLACE.isBound() ? PLACE.get() : null;
        if (p == null || bot != p.bot) return !SurvivalRestore.managed(bot);
        if (!p.passed || p.used) return false;
        p.used = true;
        return state.is(Blocks.COBBLESTONE) && context.getLevel() == bot.level()
                && context.getHand() == InteractionHand.MAIN_HAND && context.getItemInHand() == p.hand
                && context.getClickedPos().equals(p.cell) && context.getClickedFace() == p.hit.getDirection()
                && p.valid();
    }

    /** Cancel held inputs without undoing velocity, gravity or completed interactions. */
    public static void release(ServerPlayer bot) {
        if (!bot.level().getServer().isSameThread()) throw new IllegalStateException("Server thread required");
        if (!SurvivalRestore.managed(bot)) return;
        // Carpet's USE stop calls releaseUsingItem, which can fire a charged bow.
        if (bot.isSprinting()) bot.setSprinting(false);
        if (bot.isUsingItem()) bot.stopUsingItem();
        ((ServerPlayerInterface) bot).getActionPack().stopAll();
        bot.zza = 0;
        bot.xxa = 0;
        bot.setJumping(false);
        ((DigCancellation) bot.gameMode).minebot$cancelDig();
    }
}
