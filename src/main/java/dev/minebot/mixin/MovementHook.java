package dev.minebot.mixin;

import carpet.patches.EntityPlayerMPFake;
import dev.minebot.MineBot;
import dev.minebot.bot.SurvivalRestore;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.portal.TeleportTransition;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = EntityPlayerMPFake.class, remap = false)
abstract class MovementHook {
    // Release old inputs before Carpet moves this body, even if a portal transfer is later denied.
    @Inject(method = "teleport(Lnet/minecraft/world/level/portal/TeleportTransition;)Lnet/minecraft/server/level/ServerPlayer;",
            at = @At("HEAD"), cancellable = true)
    private void minebot$beforeTransfer(TeleportTransition destination, CallbackInfoReturnable<ServerPlayer> result) {
        var bot = (ServerPlayer) (Object) this;
        if (destination.newLevel() == bot.level() || !SurvivalRestore.managed(bot)) return;
        MineBot.sessions(bot.level().getServer()).ifPresent(manager -> {
            if (!manager.isOnlineBody(bot)) return;
            manager.onTransition(bot, "changing dimension");
            // An anchor respawn is a fresh admission in its destination level, never a portal transfer.
            if (manager.local()) result.setReturnValue(null);
        });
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
