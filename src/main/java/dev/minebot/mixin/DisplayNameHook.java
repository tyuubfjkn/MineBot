package dev.minebot.mixin;

import dev.minebot.display.CompanionName;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Player.class)
abstract class DisplayNameHook implements CompanionName.Holder {
    @Unique private CompanionName minebot$name;

    @Override public CompanionName minebot$name() { return minebot$name; }
    @Override public void minebot$setName(CompanionName name) { minebot$name = name; }

    @Inject(method = "getDisplayName", at = @At("HEAD"), cancellable = true)
    private void minebot$display(CallbackInfoReturnable<Component> cir) {
        if (minebot$name != null) cir.setReturnValue(minebot$name.display());
    }
}
