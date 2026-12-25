package dev.minebot.carpet;

import carpet.fakes.ServerPlayerInterface;
import carpet.helpers.EntityPlayerActionPack.Action;
import carpet.helpers.EntityPlayerActionPack.ActionType;
import dev.minebot.bot.SurvivalRestore;
import dev.minebot.task.Ticket;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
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
        bot.swing(InteractionHand.MAIN_HAND, bot.getMainHandItem().getAttackAnimation(), true);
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
        if (!bot.level().getServer().isSameThread()) throw new IllegalStateException("Server thread required");
        if (!SurvivalRestore.managed(bot)) return;
        var yaw = (float) Math.toDegrees(Math.atan2(-delta.x, delta.z));
        var pack = ((ServerPlayerInterface) bot).getActionPack();
        pack.look(yaw, 0).setForward(forward);
        if (jump && bot.onGround()) pack.start(ActionType.JUMP, Action.once());
    }

    /** Cancel held inputs without undoing velocity, gravity or completed interactions. */
    public static void release(ServerPlayer bot) {
        if (!bot.level().getServer().isSameThread()) throw new IllegalStateException("Server thread required");
        if (!SurvivalRestore.managed(bot)) return;
        // Carpet's USE stop calls releaseUsingItem, which can fire a charged bow.
        if (bot.isUsingItem()) bot.stopUsingItem();
        ((ServerPlayerInterface) bot).getActionPack().stopAll();
        bot.zza = 0;
        bot.xxa = 0;
        bot.setJumping(false);
        ((DigCancellation) bot.gameMode).minebot$cancelDig();
    }
}
