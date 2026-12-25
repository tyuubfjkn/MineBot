package dev.minebot.mixin;

import dev.minebot.carpet.ActionDriver;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** Vanilla ABORT leaves a delayed STOP completion armed. Only called for MineBot-owned bodies. */
@Mixin(ServerPlayerGameMode.class)
abstract class DigCancellationHook implements ActionDriver.DigCancellation {
    @Shadow protected ServerLevel level;
    @Shadow @Final protected ServerPlayer player;
    @Shadow private boolean isDestroyingBlock;
    @Shadow private BlockPos destroyPos;
    @Shadow private boolean hasDelayedDestroy;
    @Shadow private BlockPos delayedDestroyPos;
    @Shadow private int lastSentState;

    @Override public void minebot$cancelDig() {
        if (isDestroyingBlock) level.destroyBlockProgress(player.getId(), destroyPos, -1);
        if (hasDelayedDestroy) level.destroyBlockProgress(player.getId(), delayedDestroyPos, -1);
        isDestroyingBlock = false;
        hasDelayedDestroy = false;
        lastSentState = -1;
    }
}
