package dev.minebot.survival;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;

/** Only the three public values are sampled for a label. */
public record Vitals(float health, float maximum, int food) {
    public static Vitals read(ServerPlayer bot) {
        return new Vitals(bot.getHealth(), bot.getMaxHealth(), bot.getFoodData().getFoodLevel());
    }

    public boolean lowHealth() { return health <= maximum * 0.30F; }

    /** On demand, after owner authorization. Never include an item custom name or its NBT. */
    public static String equipment(ServerPlayer bot) {
        var hand = bot.getMainHandItem();
        String item = hand.isEmpty() ? "empty" : BuiltInRegistries.ITEM.getKey(hand.getItem()).toString();
        if (hand.isDamageableItem())
            item += " (durability " + (hand.getMaxDamage() - hand.getDamageValue()) + "/" + hand.getMaxDamage() + ")";
        int free = 0;
        for (var stack : bot.getInventory().getNonEquipmentItems()) if (stack.isEmpty()) free++;
        return "Armor " + bot.getArmorValue() + " · Main hand " + item + " · Free slots " + free;
    }
}
