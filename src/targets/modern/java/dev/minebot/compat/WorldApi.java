package dev.minebot.compat;

import com.mojang.authlib.GameProfile;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.PlayerSpawnFinder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import java.util.UUID;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.WorldData;

/** World and player operations shared by modern Minecraft targets. */
public final class WorldApi {
    private WorldApi() {}

    public static String directory(LevelResource resource) { return resource.id(); }

    public static Optional<UUID> originalOwner(WorldData data, UUID host) {
        UUID saved = data.getSinglePlayerUUID();
        return Optional.of(saved == null ? host : saved);
    }

    public static boolean hasProblems(ProblemReporter.Collector problems) {
        return PlayerApi.hasProblems(problems);
    }

    public static CommonListenerCookie cookie(GameProfile profile, ClientInformation options) {
        return PlayerApi.cookie(profile, options);
    }

    /** False previews only. The one true invocation follows a durable anchor intent. */
    public static TeleportTransition respawn(ServerPlayer player, boolean consume) {
        return player.findRespawnPositionAndUseSpawnBlock(consume, TeleportTransition.DO_NOTHING);
    }

    public static CompletableFuture<Vec3> worldSpawn(ServerLevel level, BlockPos point) {
        return PlayerSpawnFinder.findSpawn(level, point);
    }

    public static boolean isBed(Block block) { return PlayerActions.isBed(block); }
    public static boolean isSpeleothem(Block block) { return WorldTypes.isSpeleothem(block); }

    public static void swing(ServerPlayer bot) { PlayerActions.swing(bot); }

    public static ItemEntity toss(ServerPlayer bot, ItemStack stack) { return PlayerActions.toss(bot, stack); }

    public static EntityType<Display.TextDisplay> textDisplay() { return WorldTypes.textDisplay(); }
}
