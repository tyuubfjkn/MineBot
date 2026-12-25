package dev.minebot.mixin;

import dev.minebot.bot.SurvivalRestore;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerList.class)
abstract class PlayerRemovalHook {
    @Inject(method = "remove", at = @At("RETURN"))
    private void minebot$removed(ServerPlayer player, CallbackInfo ci) {
        SurvivalRestore.onRemoved(player);
    }
}
