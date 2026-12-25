package dev.minebot.carpet;

import carpet.fakes.ServerPlayerInterface;
import carpet.helpers.EntityPlayerActionPack.Action;
import carpet.helpers.EntityPlayerActionPack.ActionType;
import dev.minebot.bot.SurvivalRestore;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

public final class ActionDriver {
    private ActionDriver() {}

    public interface DigCancellation {
        void minebot$cancelDig();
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
