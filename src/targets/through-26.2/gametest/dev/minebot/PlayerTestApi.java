package dev.minebot;

import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

final class PlayerTestApi {
    private PlayerTestApi() {}

    static boolean isSwinging(ServerPlayer player) { return player.swinging; }

    static void clearInvulnerability(ServerPlayer player) {
        player.invulnerableTime = 0;
    }

    static void resetDamageTimers(ServerPlayer player) {
        // invulnerableTime also controls the cooldown between hits.
        clearInvulnerability(player);
    }

    static Vec3 position(ClientboundEntityPositionSyncPacket packet) {
        return packet.values().position();
    }

    static IntList removedIds(ClientboundRemoveEntitiesPacket packet) {
        return packet.getEntityIds();
    }
}
