package dev.minebot.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.minebot.skill.MiningDrops;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Only the actual playerDestroy invocation, with the exact tool used by vanilla, may trace drops. */
@Mixin(ServerPlayerGameMode.class)
abstract class HarvestHook {
    @WrapOperation(method = "destroyBlock", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/Block;playerDestroy(Lnet/minecraft/server/level/ServerLevel;"
            + "Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/entity/BlockEntity;"
            + "Lnet/minecraft/world/item/ItemStack;)V"))
    private void minebot$harvest(Block block, ServerLevel level, ServerPlayer bot, BlockPos pos, BlockState state,
                                  BlockEntity entity, ItemStack tool, Operation<Void> original) {
        MiningDrops.harvest(bot, pos, tool, () -> original.call(block, level, bot, pos, state, entity, tool));
    }
}
