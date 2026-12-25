package dev.minebot.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.minebot.MineBot;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Observe the section write before callbacks can replace it or make the enclosing method return null. */
@Mixin(LevelChunk.class)
abstract class BlockWriteHook {
    @ModifyExpressionValue(method = "setBlockState", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/chunk/LevelChunkSection;setBlockState(IIILnet/minecraft/world/level/block/state/BlockState;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState minebot$changed(BlockState old, BlockPos pos, BlockState requested, int flags) {
        if (old != requested && ((LevelChunk) (Object) this).getLevel() instanceof ServerLevel level
                && level.getServer().isSameThread()) {
            var manager = MineBot.sessions(level.getServer()).orElse(null);
            if (manager != null) manager.watch().changed(level, pos);
        }
        return old;
    }
}
