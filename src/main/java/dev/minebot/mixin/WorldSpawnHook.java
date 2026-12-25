package dev.minebot.mixin;

import dev.minebot.carpet.CarpetBody;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerPlayer.class)
abstract class WorldSpawnHook {
    // Vanilla's default adjustment waits on chunk tickets. Limit only this unplaced fake to the loaded centre.
    @Inject(method = "adjustSpawnLocation", at = @At("HEAD"), cancellable = true)
    private void minebot$loadedSpawn(ServerLevel level, BlockPos pos, CallbackInfoReturnable<BlockPos> result) {
        if (!CarpetBody.resolvingWorldSpawn((ServerPlayer) (Object) this)) return;
        if (!CarpetBody.clearSpawn(level, pos)) throw new IllegalStateException("World spawn unavailable");
        result.setReturnValue(pos);
    }
}
