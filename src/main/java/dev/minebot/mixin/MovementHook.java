package dev.minebot.mixin;

import carpet.patches.EntityPlayerMPFake;
import dev.minebot.MineBot;
import dev.minebot.bot.SurvivalRestore;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.portal.TeleportTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = EntityPlayerMPFake.class, remap = false)
abstract class MovementHook {
    // Carpet ignores the return value of super.teleport(), so cancel its own typed overload.
    @Inject(method = "teleport(Lnet/minecraft/world/level/portal/TeleportTransition;)Lnet/minecraft/server/level/ServerPlayer;",
            at = @At("HEAD"), cancellable = true)
    private void minebot$stayInWorld(TeleportTransition destination, CallbackInfoReturnable<ServerPlayer> result) {
        if (MineBot.blockLocalTravel((ServerPlayer) (Object) this, destination.newLevel())) result.setReturnValue(null);
    }

    // Before the fake calls ServerPlayer.tick, which consumes Carpet inputs including jump.
    @Inject(method = "tick", at = @At("HEAD"))
    private void minebot$checkMovement(CallbackInfo ci) {
        var bot = (ServerPlayer) (Object) this;
        var id = SurvivalRestore.managedId(bot);
        if (id != null) MineBot.sessions(bot.level().getServer())
                .ifPresent(manager -> manager.guard().beforeInput(id, bot));
    }
}
