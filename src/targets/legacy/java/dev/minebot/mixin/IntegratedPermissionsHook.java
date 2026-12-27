package dev.minebot.mixin;

import dev.minebot.command.CompanionPermissions;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.server.players.NameAndId;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Explicit op grants refresh permissions immediately, before the next ownership check. */
@Mixin(MinecraftServer.class)
abstract class IntegratedPermissionsHook {
    @Inject(method = "getProfilePermissions(Lnet/minecraft/server/players/NameAndId;)"
            + "Lnet/minecraft/server/permissions/LevelBasedPermissionSet;", at = @At("HEAD"), cancellable = true)
    private void minebot$survivalOnly(NameAndId profile, CallbackInfoReturnable<LevelBasedPermissionSet> result) {
        if (CompanionPermissions.restricted((Object) this instanceof IntegratedServer, profile))
            result.setReturnValue(LevelBasedPermissionSet.forLevel(PermissionLevel.ALL));
    }
}
