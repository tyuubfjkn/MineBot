package dev.minebot.mixin;

import dev.minebot.MineBot;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.level.GameType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Both the menu and /publish enter here before the server opens its listener. */
@Mixin(IntegratedServer.class)
abstract class IntegratedServerHook {
    @Inject(method = "publishServer(Lnet/minecraft/world/level/GameType;ZI)Z", at = @At("HEAD"))
    private void minebot$beforePublish(GameType mode, boolean allowCommands, int port,
                                       CallbackInfoReturnable<Boolean> result) {
        var server = (IntegratedServer) (Object) this;
        if (!server.isPublished()) MineBot.beforeLan(server);
    }
}
