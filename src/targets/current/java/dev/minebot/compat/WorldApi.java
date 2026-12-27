package dev.minebot.compat;

import com.mojang.authlib.GameProfile;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ClientDebugInfo;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.Prediction;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SpeleothemBlock;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.WorldData;

/** Minecraft 26.4 world and player operations. */
public final class WorldApi {
    private WorldApi() {}

    public static String directory(LevelResource resource) { return resource.id(); }

    public static Optional<UUID> originalOwner(WorldData data, UUID host) {
        UUID saved = data.getSinglePlayerUUID();
        return Optional.of(saved == null ? host : saved);
    }

    public static boolean hasProblems(ProblemReporter.Collector problems) {
        return problems.hasAnyProblems();
    }

    public static CommonListenerCookie cookie(GameProfile profile, ClientInformation options) {
        return new CommonListenerCookie(profile, 0, options, false, new ClientDebugInfo());
    }

    public static boolean isBed(Block block) { return block instanceof AbstractBedBlock; }
    public static boolean isSpeleothem(Block block) { return block instanceof SpeleothemBlock; }

    public static void swing(ServerPlayer bot) {
        bot.swing(InteractionHand.MAIN_HAND, bot.getMainHandItem().getAttackAnimation(), true);
    }

    public static ItemEntity toss(ServerPlayer bot, ItemStack stack) {
        return bot.drop(stack, true, Prediction.SERVER_ONLY);
    }

    public static EntityType<Display.TextDisplay> textDisplay() { return EntityTypes.TEXT_DISPLAY; }
}
