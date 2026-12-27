package dev.minebot.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.minebot.skill.MiningDrops;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Only the actual playerDestroy invocation, with the exact tool used by vanilla, may trace drops. */
@Mixin(ServerPlayerGameMode.class)
abstract class HarvestHook {
    @WrapOperation(method = "destroyBlock", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/Block;playerDestroy(Lnet/minecraft/world/level/Level;"
            + "Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/core/BlockPos;"
            + "Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/entity/BlockEntity;"
            + "Lnet/minecraft/world/item/ItemStack;)V"))
    private void minebot$harvest(Block block, Level level, Player actor, BlockPos pos, BlockState state,
                                  BlockEntity entity, ItemStack tool, Operation<Void> original) {
        Runnable vanilla = () -> original.call(block, level, actor, pos, state, entity, tool);
        if (actor instanceof ServerPlayer bot) MiningDrops.harvest(bot, pos, tool, vanilla);
        else vanilla.run();
    }
}
