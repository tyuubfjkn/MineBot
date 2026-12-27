package dev.minebot.compat;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;

final class PlayerActions {
    private PlayerActions() {}

    static boolean isBed(Block block) { return block instanceof BedBlock; }

    static void swing(ServerPlayer bot) {
        bot.swing(InteractionHand.MAIN_HAND, true);
    }

    static ItemEntity toss(ServerPlayer bot, ItemStack stack) {
        // Vanilla ServerPlayer.drop(boolean) uses a directed toss with thrower attribution.
        return bot.drop(stack, false, true);
    }
}
