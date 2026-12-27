package dev.minebot.compat;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Prediction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.Block;

final class PlayerActions {
    private PlayerActions() {}

    static boolean isBed(Block block) { return block instanceof AbstractBedBlock; }

    static void swing(ServerPlayer bot) {
        bot.swing(InteractionHand.MAIN_HAND, bot.getMainHandItem().getAttackAnimation(), true);
    }

    static ItemEntity toss(ServerPlayer bot, ItemStack stack) {
        return bot.drop(stack, true, Prediction.SERVER_ONLY);
    }
}
