package dev.minebot.survival;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.LongSupplier;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/** Ordinary requests for one online companion. Player danger warnings bypass this entirely. */
public final class Needs {
    public enum Kind { HEALTH, FOOD, PICKAXE, WORN_PICKAXE, TOOL, SPACE, COBBLESTONE, DROPS }
    public enum Notice { NONE, READY, FOOD, SUPPLIES, TOOL, SPACE }

    private final LongSupplier millis;
    private final EnumSet<Kind> unresolved = EnumSet.noneOf(Kind.class);
    private final Map<Kind, Long> sent = new EnumMap<>(Kind.class);

    public Needs(LongSupplier millis) { this.millis = millis; }

    public static int missing(String item, int required, int available) {
        if (item == null || item.isBlank() || required < 0 || available < 0)
            throw new IllegalArgumentException("Invalid supply count");
        return Math.max(0, required - available);
    }

    public static Map<Kind, Integer> bridge(int left, int stock) {
        int gap = missing("cobblestone", left, stock);
        return gap == 0 ? Map.of() : Map.of(Kind.COBBLESTONE, gap);
    }

    /** Only the skill can identify the undelivered share of a merged stack. */
    public static Map<Kind, Integer> delivery(int left, int earned) {
        int gap = missing("drops", left, earned);
        return gap == 0 ? Map.of() : Map.of(Kind.DROPS, gap);
    }

    private static boolean ironPick(ItemStack stack) {
        return !stack.isEmpty() && !stack.isBroken() && stack.is(ItemTags.PICKAXES)
                && stack.isCorrectToolForDrops(Blocks.IRON_ORE.defaultBlockState());
    }

    /** Baseline raw-iron pickup. The mining skill must check actual drop types/counts for enchanted tools. */
    public static Map<Kind, Integer> mining(ServerPlayer bot) {
        var inventory = bot.getInventory();
        var gaps = new EnumMap<Kind, Integer>(Kind.class);
        if (!inventory.hasAnyMatching(Needs::ironPick)) gaps.put(Kind.PICKAXE, 1);
        if (inventory.getFreeSlot() < 0 && inventory.getSlotWithRemainingSpace(new ItemStack(Items.RAW_IRON)) < 0)
            gaps.put(Kind.SPACE, 1);
        return gaps;
    }

    private static boolean worn(ItemStack stack) {
        return stack.isDamageableItem() && (stack.getMaxDamage() - stack.getDamageValue()) * 10L <= stack.getMaxDamage();
    }

    private static boolean replacement(ItemStack hand, ItemStack spare) {
        if (spare.isEmpty() || worn(spare)) return false;
        if (ironPick(hand)) return ironPick(spare);
        return spare.is(hand.getItem()) || hand.is(ItemTags.PICKAXES) && spare.is(ItemTags.PICKAXES)
                || hand.is(ItemTags.AXES) && spare.is(ItemTags.AXES)
                || hand.is(ItemTags.SHOVELS) && spare.is(ItemTags.SHOVELS)
                || hand.is(ItemTags.HOES) && spare.is(ItemTags.HOES);
    }

    public static Map<Kind, Integer> observe(ServerPlayer bot, Vitals values, Map<Kind, Integer> task) {
        var gaps = new EnumMap<Kind, Integer>(Kind.class);
        gaps.putAll(task);
        if (values.lowHealth()) gaps.put(Kind.HEALTH, 1);
        var inventory = bot.getInventory();
        if (values.food() <= 6 && !inventory.hasAnyMatching(stack -> !stack.isEmpty()
                && stack.has(DataComponents.CONSUMABLE) && stack.has(DataComponents.FOOD)
                && stack.get(DataComponents.FOOD).nutrition() > 0)) gaps.put(Kind.FOOD, 1);
        var hand = bot.getMainHandItem();
        if (!gaps.containsKey(Kind.PICKAXE) && hand.has(DataComponents.TOOL) && worn(hand)
                && !inventory.hasAnyMatching(spare -> replacement(hand, spare)))
            gaps.put(hand.is(ItemTags.PICKAXES) ? Kind.WORN_PICKAXE : Kind.TOOL, 1);
        if (inventory.getFreeSlot() < 0 && inventory.getNonEquipmentItems().stream()
                .noneMatch(stack -> stack.getCount() < stack.getMaxStackSize())) gaps.put(Kind.SPACE, 1);
        return gaps;
    }

    public static Notice notice(Map<Kind, Integer> gaps, boolean paused, boolean ready) {
        if (ready) return Notice.READY;
        if (gaps.containsKey(Kind.FOOD)) return Notice.FOOD;
        if (paused) return Notice.SUPPLIES;
        if (gaps.containsKey(Kind.WORN_PICKAXE) || gaps.containsKey(Kind.TOOL)) return Notice.TOOL;
        if (gaps.containsKey(Kind.SPACE)) return Notice.SPACE;
        return Notice.NONE;
    }

    /** Only rising edges can notify. A deadline alone never sends a reminder. */
    public Map<Kind, Integer> requests(Map<Kind, Integer> gaps) {
        long now = millis.getAsLong();
        unresolved.retainAll(gaps.keySet());
        var fresh = new EnumMap<Kind, Integer>(Kind.class);
        gaps.forEach((kind, count) -> {
            if (!unresolved.add(kind)) return;
            if (sent.containsKey(kind) && now - sent.get(kind) < 60_000) return;
            sent.put(kind, now);
            fresh.put(kind, count);
        });
        return fresh;
    }

    public static String describe(Map<Kind, Integer> gaps) {
        var lines = new StringJoiner(" ");
        gaps.forEach((kind, count) -> lines.add(switch (kind) {
            case HEALTH -> "I'm low on health. Can you help me?";
            case FOOD -> "I'm low on food. Can you bring me some?";
            case PICKAXE -> "Can you give me a stone pickaxe or better?";
            case WORN_PICKAXE, TOOL -> "My " + (kind == Kind.WORN_PICKAXE ? "pickaxe" : "tool")
                    + " is nearly broken. Do you have a spare?";
            case SPACE -> "Can you free up some inventory space?";
            case COBBLESTONE -> "I need " + count + " more cobblestone.";
            case DROPS -> "I'm missing " + count + " of the drops for delivery.";
        }));
        return lines.toString();
    }
}
