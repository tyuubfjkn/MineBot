package dev.minebot;

import it.unimi.dsi.fastutil.ints.IntList;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.Commands;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.cow.Cow;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/** 1.21.11 test fixtures and observations, separate from the behavior under test. */
final class GameTestApi {
    private GameTestApi() {}

    static EntityType<Zombie> zombie() { return EntityType.ZOMBIE; }
    static EntityType<Cow> cow() { return EntityType.COW; }
    static Block redBed() { return Blocks.RED_BED; }

    static boolean isSwinging(ServerPlayer player) { return player.swinging; }

    static void clearInvulnerability(ServerPlayer player) {
        player.invulnerableTime = 0;
    }

    static void resetDamageTimers(ServerPlayer player) {
        // In this version invulnerableTime also controls the cooldown between hits.
        clearInvulnerability(player);
    }

    static Vec3 position(ClientboundEntityPositionSyncPacket packet) {
        return packet.values().position();
    }

    static IntList removedIds(ClientboundRemoveEntitiesPacket packet) {
        return packet.getEntityIds();
    }

    static CommandBuildContext validationContext(GameTestHelper test) {
        return Commands.createValidationContext(test.getLevel().registryAccess());
    }

    static RandomSource randomSequence(ServerLevel level, Identifier id) {
        return level.getRandomSequence(id);
    }

    static void fireUnload(ServerLevel level) {
        ServerWorldEvents.UNLOAD.invoker().onWorldUnload(level.getServer(), level);
    }
}
