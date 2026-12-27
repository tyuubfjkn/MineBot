package dev.minebot;

import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

final class PlayerTestApi {
    private PlayerTestApi() {}

    static boolean isSwinging(ServerPlayer player) { return player.isSwinging(); }

    static void clearInvulnerability(ServerPlayer player) {
        player.setInvulnerableTime(0);
    }

    static void resetDamageTimers(ServerPlayer player) {
        clearInvulnerability(player);
        player.damageCooldownTime = 0;
    }

    static Vec3 position(ClientboundEntityPositionSyncPacket packet) {
        return packet.position().endPosition();
    }

    static IntList removedIds(ClientboundRemoveEntitiesPacket packet) {
        return packet.entityIds();
    }
}
