package dev.minebot.mixin;

import dev.minebot.bot.SurvivalRestore;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.enchantment.EnchantedItemInUse;
import net.minecraft.world.item.enchantment.effects.ReplaceDisk;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Frost Walker has no construction ticket. Leave equipment, immunity and other effects intact. */
@Mixin(ReplaceDisk.class)
abstract class EquipmentBlockHook {
    @Inject(method = "apply", at = @At("HEAD"), cancellable = true)
    private void minebot$preventEquipmentWrite(ServerLevel level, int strength, EnchantedItemInUse item,
                                               Entity entity, Vec3 position, CallbackInfo ci) {
        if (entity instanceof ServerPlayer wearer && item.owner() == wearer && SurvivalRestore.managed(wearer))
            ci.cancel();
    }
}
