package dev.minebot.carpet;

import carpet.fakes.ServerPlayerInterface;
import dev.minebot.bot.SurvivalRestore;
import net.minecraft.server.level.ServerPlayer;

public final class ActionDriver {
    private ActionDriver() {}

    public interface DigCancellation {
        void minebot$cancelDig();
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
