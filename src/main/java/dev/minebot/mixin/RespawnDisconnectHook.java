package dev.minebot.mixin;

import dev.minebot.bot.SurvivalRestore;
import dev.minebot.carpet.CarpetBody;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerGamePacketListenerImpl.class)
abstract class RespawnDisconnectHook {
    @Shadow public ServerPlayer player;
    @Unique private ServerPlayer minebot$disconnected;

    // Shutdown may have to disconnect a dying bot before Carpet's queued death callback runs.
    // A second removal would overwrite the verified save or evict the replacement with the same UUID.
    @Inject(method = "onDisconnect", at = @At("HEAD"), cancellable = true)
    private void minebot$once(DisconnectionDetails details, CallbackInfo ci) {
        if (!CarpetBody.fake(player)) return;
        if (minebot$disconnected == player) ci.cancel();
        else if (SurvivalRestore.managed(player)) minebot$disconnected = player;
    }
}
