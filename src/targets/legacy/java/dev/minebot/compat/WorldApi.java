package dev.minebot.compat;

import com.mojang.authlib.GameProfile;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.WorldData;

/** Minecraft 1.21.11 world and player operations. */
public final class WorldApi {
    private WorldApi() {}

    public static String directory(LevelResource resource) { return resource.getId(); }

    public static Optional<UUID> originalOwner(WorldData data, UUID host) {
        return loadedOwner(data.getLoadedPlayerTag(), host);
    }

    static Optional<UUID> loadedOwner(CompoundTag player, UUID host) {
        if (player == null) return Optional.of(host);
        // CompoundTag.read accepts partial results, including a UUID with trailing words.
        if (!(player.get("UUID") instanceof IntArrayTag id)) return Optional.empty();
        return UUIDUtil.CODEC.parse(NbtOps.INSTANCE, id).result();
    }

    public static boolean hasProblems(ProblemReporter.Collector problems) {
        return !problems.isEmpty();
    }

    public static CommonListenerCookie cookie(GameProfile profile, ClientInformation options) {
        return new CommonListenerCookie(profile, 0, options, false);
    }

    public static boolean isBed(Block block) { return block instanceof BedBlock; }
    public static boolean isSpeleothem(Block block) { return block instanceof PointedDripstoneBlock; }

    public static void swing(ServerPlayer bot) {
        bot.swing(InteractionHand.MAIN_HAND, true);
    }

    public static ItemEntity toss(ServerPlayer bot, ItemStack stack) {
        // Vanilla ServerPlayer.drop(boolean) uses a directed toss with thrower attribution.
        return bot.drop(stack, false, true);
    }

    public static EntityType<Display.TextDisplay> textDisplay() { return EntityType.TEXT_DISPLAY; }
}
