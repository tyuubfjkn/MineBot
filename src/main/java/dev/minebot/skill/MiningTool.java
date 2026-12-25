package dev.minebot.skill;

import dev.minebot.survival.Needs;
import java.util.Map;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.state.BlockState;

/** Vanilla iron ore loot bounds. Do not roll loot or consume the world's RNG for planning. */
record MiningTool(int slot, Map<Needs.Kind, Integer> gaps) {
    static MiningTool choose(ServerPlayer bot, BlockState ore) {
        var inventory = bot.getInventory();
        boolean pick = false;
        int selected = inventory.getSelectedSlot();
        var items = inventory.getNonEquipmentItems();
        for (int i = 0; i < items.size(); i++) {
            int slot = (selected + i) % items.size();
            var stack = items.get(slot);
            if (!usable(stack, ore)) continue;
            pick = true;
            if (space(inventory, stack, ore)) return new MiningTool(slot, Map.of());
        }
        return new MiningTool(-1, pick ? Map.of(Needs.Kind.SPACE, 1) : Map.of(Needs.Kind.PICKAXE, 1));
    }

    static boolean equipped(ServerPlayer bot, BlockState ore) {
        var hand = bot.getMainHandItem();
        return usable(hand, ore) && bot.hasCorrectToolForDrops(ore) && space(bot.getInventory(), hand, ore);
    }

    private static boolean usable(ItemStack stack, BlockState ore) {
        return !stack.isEmpty() && !stack.isBroken() && stack.is(ItemTags.PICKAXES)
                && stack.isCorrectToolForDrops(ore);
    }

    private static boolean space(Inventory inventory, ItemStack tool, BlockState ore) {
        boolean silk = false;
        int fortune = 0;
        for (var enchant : tool.getEnchantments().entrySet()) {
            if (enchant.getKey().is(Enchantments.SILK_TOUCH)) silk = enchant.getIntValue() > 0;
            if (enchant.getKey().is(Enchantments.FORTUNE)) fortune = enchant.getIntValue();
        }
        var drop = new ItemStack(silk ? ore.getBlock().asItem() : Items.RAW_IRON);
        int needed = silk ? 1 : 1 + fortune;
        for (var stack : inventory.getNonEquipmentItems()) {
            if (stack.isEmpty()) needed -= drop.getMaxStackSize();
            else if (ItemStack.isSameItemSameComponents(drop, stack))
                needed -= drop.getMaxStackSize() - stack.getCount();
            if (needed <= 0) return true;
        }
        return false;
    }

    void equip(ServerPlayer bot) {
        var inventory = bot.getInventory();
        if (slot == inventory.getSelectedSlot()) return;
        if (Inventory.isHotbarSlot(slot)) inventory.setSelectedSlot(slot);
        else inventory.pickSlot(slot);
    }
}
