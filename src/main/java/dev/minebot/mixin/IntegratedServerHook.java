package dev.minebot.mixin;

import dev.minebot.MineBot;
import dev.minebot.carpet.CarpetBody;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.players.NameAndId;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Only loaded in a physical client. The menu and /publish both enter the two-argument overload. */
@Mixin(IntegratedServer.class)
abstract class IntegratedServerHook {
    @Inject(method = "publishServer(Lnet/minecraft/server/MinecraftServer$MultiplayerScope;I)Z", at = @At("HEAD"))
    private void minebot$beforePublish(MinecraftServer.MultiplayerScope scope, int port,
                                       CallbackInfoReturnable<Boolean> result) {
        var server = (MinecraftServer) (Object) this;
        if (scope != MinecraftServer.MultiplayerScope.OFF && !server.isPublished())
            MineBot.beforeLan(server);
    }

    // The LAN menu can give guests command access before publishServer runs.
    @Inject(method = "getProfilePermissions", at = @At("HEAD"), cancellable = true)
    private void minebot$survivalOnly(NameAndId profile, CallbackInfoReturnable<LevelBasedPermissionSet> result) {
        if (profile.id().version() == 8 && CarpetBody.reserved(profile.name()))
            result.setReturnValue(LevelBasedPermissionSet.ALL);
    }
}
