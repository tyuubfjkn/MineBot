package dev.minebot.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.minebot.carpet.ActionDriver;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerPlayerGameMode.class)
abstract class BlockUseHook {
    @WrapMethod(method = "useItemOn")
    private InteractionResult minebot$use(ServerPlayer player, Level level, ItemStack stack, InteractionHand hand,
                                          BlockHitResult hit, Operation<InteractionResult> original) {
        // PASS skips the entire block interaction while retaining vanilla air-use (shield, food).
        if (!ActionDriver.enterUse(player, stack, hand, hit)) return InteractionResult.PASS;
        return original.call(player, level, stack, hand, hit);
    }

    // Fabric UseBlockCallback runs at HEAD. Even a PASS can invalidate the original request.
    @Inject(method = "useItemOn", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"),
            cancellable = true)
    private void minebot$afterCallbacks(ServerPlayer player, Level level, ItemStack stack, InteractionHand hand,
                                         BlockHitResult hit, CallbackInfoReturnable<InteractionResult> result) {
        if (!ActionDriver.afterCallbacks(player)) result.setReturnValue(InteractionResult.FAIL);
    }
}
