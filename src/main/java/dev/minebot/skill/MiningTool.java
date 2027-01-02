package dev.minebot.skill;

import dev.minebot.survival.Needs;
import dev.minebot.world.WorldWatch;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.pattern.BlockInWorld;
import net.minecraft.world.phys.AABB;

/** Vanilla iron ore loot bounds. Do not roll loot or consume the world's RNG for planning. */
record MiningTool(int slot, Map<Needs.Kind, Integer> gaps, boolean adventureDenied) {
    static MiningTool choose(ServerPlayer bot, BlockPos pos, BlockState ore, Map<Item, Integer> reserved) {
        var inventory = bot.getInventory();
        boolean denied = false;
        boolean pick = false;
        int selected = inventory.getSelectedSlot();
        var items = inventory.getNonEquipmentItems();
        for (int i = 0; i < items.size(); i++) {
            int slot = (selected + i) % items.size();
            var stack = items.get(slot);
            if (!usable(stack, ore)) continue;
            if (!permitted(bot, stack, pos)) {
                denied = true;
                continue;
            }
            pick = true;
            if (bot.isCreative() || space(inventory, stack, ore, reserved)) return new MiningTool(slot, Map.of(), false);
        }
        return new MiningTool(-1, pick ? Map.of(Needs.Kind.SPACE, 1) : Map.of(Needs.Kind.PICKAXE, 1), denied && !pick);
    }

    static boolean equipped(ServerPlayer bot, BlockPos pos, BlockState ore, Map<Item, Integer> reserved) {
        var hand = bot.getMainHandItem();
        return usable(hand, ore) && permitted(bot, hand, pos) && bot.hasCorrectToolForDrops(ore)
                && (bot.isCreative() || space(bot.getInventory(), hand, ore, reserved));
    }

    private static boolean permitted(ServerPlayer bot, ItemStack stack, BlockPos pos) {
        return bot.gameMode() != GameType.ADVENTURE
                || WorldWatch.loaded(bot.level(), new AABB(pos))
                && stack.canBreakBlockInAdventureMode(new BlockInWorld(bot.level(), pos, false));
    }

    private static boolean usable(ItemStack stack, BlockState ore) {
        return !stack.isEmpty() && !stack.isBroken() && stack.is(ItemTags.PICKAXES)
                && stack.isCorrectToolForDrops(ore);
    }

    static void reserve(Map<Item, Integer> counts, ItemStack tool, BlockState ore) {
        boolean silk = false;
        int fortune = 0;
        for (var enchant : tool.getEnchantments().entrySet()) {
            if (enchant.getKey().is(Enchantments.SILK_TOUCH)) silk = enchant.getIntValue() > 0;
            if (enchant.getKey().is(Enchantments.FORTUNE)) fortune = enchant.getIntValue();
        }
        counts.merge(silk ? ore.getBlock().asItem() : Items.RAW_IRON, silk ? 1 : 1 + fortune, Integer::sum);
    }

    private static boolean space(Inventory inventory, ItemStack tool, BlockState ore, Map<Item, Integer> reserved) {
        var required = new HashMap<>(reserved);
        reserve(required, tool, ore);
        var items = inventory.getNonEquipmentItems();
        int empty = 0;
        for (var stack : items) if (stack.isEmpty()) empty++;
        // One empty slot cannot simultaneously hold raw iron and a Silk Touch block.
        for (var entry : required.entrySet()) {
            var drop = new ItemStack(entry.getKey());
            int left = entry.getValue();
            for (var stack : items) {
                if (ItemStack.isSameItemSameComponents(drop, stack))
                    left -= drop.getMaxStackSize() - stack.getCount();
                if (left <= 0) break;
            }
            if (left > 0) empty -= Math.ceilDiv(left, drop.getMaxStackSize());
            if (empty < 0) return false;
        }
        return true;
    }

    void equip(ServerPlayer bot) {
        var inventory = bot.getInventory();
        if (slot == inventory.getSelectedSlot()) return;
        if (Inventory.isHotbarSlot(slot)) inventory.setSelectedSlot(slot);
        else inventory.pickSlot(slot);
    }
}
