package dev.minebot.mixin;

import carpet.patches.EntityPlayerMPFake;
import dev.minebot.MineBot;
import dev.minebot.bot.SurvivalRestore;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Before the fake calls ServerPlayer.tick, which consumes Carpet inputs including jump. */
@Mixin(value = EntityPlayerMPFake.class, remap = false)
abstract class MovementHook {
    @Inject(method = "tick", at = @At("HEAD"))
    private void minebot$checkMovement(CallbackInfo ci) {
        var bot = (ServerPlayer) (Object) this;
        var id = SurvivalRestore.managedId(bot);
        if (id != null) MineBot.sessions(bot.level().getServer())
                .ifPresent(manager -> manager.guard().beforeInput(id, bot));
    }
}
