package dev.minebot.mixin;

import dev.minebot.MineBot;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** In 26.2 the publish overload changed, but profile permissions still belong to MinecraftServer. */
@Mixin(IntegratedServer.class)
abstract class IntegratedServerHook {
    @Inject(method = "publishServer(Lnet/minecraft/server/MinecraftServer$MultiplayerScope;I)Z", at = @At("HEAD"))
    private void minebot$beforePublish(MinecraftServer.MultiplayerScope scope, int port,
                                       CallbackInfoReturnable<Boolean> result) {
        var server = (MinecraftServer) (Object) this;
        if (scope != MinecraftServer.MultiplayerScope.OFF && !server.isPublished())
            MineBot.beforeLan(server);
    }
}
