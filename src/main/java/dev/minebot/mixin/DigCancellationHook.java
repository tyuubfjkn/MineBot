package dev.minebot.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.minebot.MineBot;
import dev.minebot.carpet.ActionDriver;
import dev.minebot.skill.MiningDrops;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Observe effective game mode changes and guard delayed mining on MineBot-owned bodies. */
@Mixin(ServerPlayerGameMode.class)
abstract class DigCancellationHook implements ActionDriver.DigCancellation {
    @Shadow protected ServerLevel level;
    @Shadow @Final protected ServerPlayer player;
    @Shadow private boolean isDestroyingBlock;
    @Shadow private BlockPos destroyPos;
    @Shadow private boolean hasDelayedDestroy;
    @Shadow private BlockPos delayedDestroyPos;
    @Shadow private int lastSentState;
    @Shadow private int gameTicks;
    @Shadow private int destroyProgressStart;

    @Inject(method = "changeGameModeForPlayer", at = @At("RETURN"))
    private void minebot$modeChanged(GameType mode, CallbackInfoReturnable<Boolean> result) {
        if (result.getReturnValueZ() && mode != GameType.SURVIVAL) MineBot.leftSurvival(player);
    }

    @Override public int minebot$digTicks(BlockPos pos) {
        return isDestroyingBlock && destroyPos.equals(pos) ? gameTicks - destroyProgressStart + 1 : 0;
    }

    @Inject(method = "destroyBlock", at = @At("HEAD"), cancellable = true)
    private void minebot$enter(BlockPos pos, CallbackInfoReturnable<Boolean> result) {
        if (!ActionDriver.enterDestroy(player, pos)) result.setReturnValue(false);
    }

    // Fabric BEFORE and playerWillDestroy can invalidate authority even during an instant break.
    @Inject(method = "destroyBlock", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;removeBlock(Lnet/minecraft/core/BlockPos;Z)Z"),
            cancellable = true)
    private void minebot$check(BlockPos pos, CallbackInfoReturnable<Boolean> result) {
        if (!ActionDriver.beforeRemoval(player, pos)) result.setReturnValue(false);
    }

    @ModifyExpressionValue(method = "destroyBlock", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/level/ServerLevel;removeBlock(Lnet/minecraft/core/BlockPos;Z)Z"))
    private boolean minebot$observe(boolean removed, BlockPos pos) {
        if (removed) ActionDriver.removed(player, pos);
        return removed;
    }

    @WrapOperation(method = "destroyBlock", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/Block;playerDestroy(Lnet/minecraft/server/level/ServerLevel;"
            + "Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/entity/BlockEntity;"
            + "Lnet/minecraft/world/item/ItemStack;)V"))
    private void minebot$harvest(Block block, ServerLevel level, ServerPlayer bot, BlockPos pos, BlockState state,
                                  BlockEntity entity, ItemStack tool, Operation<Void> original) {
        MiningDrops.harvest(bot, pos, tool, () -> original.call(block, level, bot, pos, state, entity, tool));
    }

    @Override public void minebot$cancelDig() {
        if (isDestroyingBlock) level.destroyBlockProgress(player.getId(), destroyPos, -1);
        if (hasDelayedDestroy) level.destroyBlockProgress(player.getId(), delayedDestroyPos, -1);
        isDestroyingBlock = false;
        hasDelayedDestroy = false;
        lastSentState = -1;
    }
}
