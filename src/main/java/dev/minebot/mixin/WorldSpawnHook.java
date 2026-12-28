package dev.minebot.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.minebot.carpet.CarpetBody;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRules;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerPlayer.class)
abstract class WorldSpawnHook {
    // The vanilla blocking wrapper cannot run on a tick. Let the unplaced fake poll the same search.
    @Inject(method = "adjustSpawnLocation", at = @At("HEAD"), cancellable = true)
    private void minebot$loadedSpawn(ServerLevel level, BlockPos pos, CallbackInfoReturnable<BlockPos> result) {
        var adjusted = CarpetBody.worldSpawn((ServerPlayer) (Object) this, level, pos);
        if (adjusted != null) result.setReturnValue(adjusted);
    }

    // restoreFrom reads the destination's current game rules. Only this new body needs the death-time rule.
    @WrapOperation(method = "restoreFrom", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/gamerules/GameRules;get(Lnet/minecraft/world/level/gamerules/GameRule;)Ljava/lang/Object;"))
    private Object minebot$deathRule(GameRules rules, GameRule<?> rule, Operation<Object> original) {
        if (rule == GameRules.KEEP_INVENTORY) {
            Boolean keep = CarpetBody.deathRule((ServerPlayer) (Object) this);
            if (keep != null) return keep;
        }
        return original.call(rules, rule);
    }
}
