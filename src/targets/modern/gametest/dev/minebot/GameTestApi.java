package dev.minebot;

import it.unimi.dsi.fastutil.ints.IntList;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/** Modern test fixtures and observations, separate from the behavior under test. */
final class GameTestApi {
    private GameTestApi() {}

    static EntityType<Zombie> zombie() { return EntityTypes.ZOMBIE; }
    static EntityType<Cow> cow() { return EntityTypes.COW; }
    static Block redBed() { return Blocks.BED.red(); }

    static boolean isSwinging(ServerPlayer player) { return PlayerTestApi.isSwinging(player); }

    static void clearInvulnerability(ServerPlayer player) {
        PlayerTestApi.clearInvulnerability(player);
    }

    static void resetDamageTimers(ServerPlayer player) {
        PlayerTestApi.resetDamageTimers(player);
    }

    static Vec3 position(ClientboundEntityPositionSyncPacket packet) {
        return PlayerTestApi.position(packet);
    }

    static IntList removedIds(ClientboundRemoveEntitiesPacket packet) {
        return PlayerTestApi.removedIds(packet);
    }

    static RandomSource randomSequence(ServerLevel level, Identifier id) {
        return level.getServer().getRandomSequence(id);
    }

    static void fireUnload(ServerLevel level) {
        ServerLevelEvents.UNLOAD.invoker().onLevelUnload(level.getServer(), level);
    }
}
