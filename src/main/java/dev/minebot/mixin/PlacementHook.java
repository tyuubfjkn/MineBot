package dev.minebot.mixin;

import dev.minebot.carpet.ActionDriver;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BlockItem.class)
abstract class PlacementHook {
    @Inject(method = "placeBlock", at = @At("HEAD"), cancellable = true)
    private void minebot$beforePlacement(BlockPlaceContext context, BlockState state, CallbackInfoReturnable<Boolean> result) {
        if (context.getPlayer() instanceof ServerPlayer player && !ActionDriver.beforePlacement(player, context, state))
            result.setReturnValue(false);
    }
}
