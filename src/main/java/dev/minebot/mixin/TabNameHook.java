package dev.minebot.mixin;

import dev.minebot.display.CompanionName;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerPlayer.class)
abstract class TabNameHook {
    @Inject(method = "getTabListDisplayName", at = @At("HEAD"), cancellable = true)
    private void minebot$tab(CallbackInfoReturnable<Component> cir) {
        var name = ((CompanionName.Holder) this).minebot$name();
        if (name != null) cir.setReturnValue(name.display());
    }
}
