package dev.minebot.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.minebot.skill.MiningDrops.Carrier;
import dev.minebot.skill.MiningDrops.Receipt;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ItemEntity.class)
abstract class PickupHook implements Carrier {
    @Unique private Receipt minebot$receipt;

    @Override public Receipt minebot$receipt() { return minebot$receipt; }
    @Override public void minebot$receipt(Receipt receipt) { minebot$receipt = receipt; }

    @WrapOperation(method = "playerTouch", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/player/Inventory;add(Lnet/minecraft/world/item/ItemStack;)Z"))
    private boolean minebot$add(Inventory inventory, ItemStack stack, Operation<Boolean> original, Player player) {
        if (minebot$receipt == null) return original.call(inventory, stack);
        return minebot$receipt.pickup((ItemEntity) (Object) this, player, stack, () -> original.call(inventory, stack));
    }

    @WrapOperation(method = "merge(Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/world/item/ItemStack;"
            + "Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/world/item/ItemStack;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/item/ItemEntity;merge("
            + "Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/world/item/ItemStack;"
            + "Lnet/minecraft/world/item/ItemStack;)V"))
    private static void minebot$merge(ItemEntity into, ItemStack dst, ItemStack src, Operation<Void> original,
                                       ItemEntity destination, ItemStack target, ItemEntity source, ItemStack stack) {
        int before = src.getCount();
        original.call(into, dst, src);
        if (before <= src.getCount()) return;
        var a = ((Carrier) destination).minebot$receipt();
        var b = ((Carrier) source).minebot$receipt();
        if (a != null) a.mixed();
        if (b != null) b.mixed();
    }
}
