package dev.minebot.compat;

import dev.minebot.carpet.CarpetBody;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.Team;

/** Older clients have no name-distance attribute. Never replace a real scoreboard membership. */
public final class NativeNameTag {
    private final ServerPlayer body;
    private final PlayerTeam hidden;
    private final Map<ServerGamePacketListenerImpl, ServerPlayer> sent = new IdentityHashMap<>();

    public NativeNameTag(ServerPlayer body) {
        this.body = body;
        // Isolated packet data only. A distinct team per entity keeps other companions non-allies.
        var packets = new Scoreboard();
        hidden = packets.addPlayerTeam("mb" + UUID.randomUUID().toString().replace("-", "").substring(0, 14));
        hidden.setNameTagVisibility(Team.Visibility.NEVER);
        hidden.setCollisionRule(Team.CollisionRule.ALWAYS);
        packets.addPlayerToTeam(body.getScoreboardName(), hidden);
    }

    private boolean reserved() {
        return body.level().getServer().getScoreboard().getPlayerTeam(hidden.getName()) != null;
    }

    public boolean available() { return body.getTeam() == null && !reserved(); }

    public void tracking(ServerPlayer viewer, boolean start) {
        var connection = viewer.connection;
        if (connection == null || CarpetBody.fake(viewer)) return;
        if (!start || !available()) {
            // A late STOP for a respawned viewer must not remove the successor's team.
            if (sent.remove(connection, viewer)) remove(connection);
        } else if (connection.player == viewer && connection.isAcceptingMessages()
                && sent.put(connection, viewer) == null) {
            connection.send(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(hidden, true));
        }
    }

    // Real team changes can happen without the client losing entity tracking.
    public void sync() {
        if (!available()) {
            clear();
            return;
        }
        var tracking = PlayerLookup.tracking(body);
        for (var viewer : tracking) tracking(viewer, true);
        sent.entrySet().removeIf(entry -> {
            if (tracking.contains(entry.getValue()) && entry.getKey().player == entry.getValue()
                    && entry.getValue().connection == entry.getKey()) return false;
            remove(entry.getKey());
            return true;
        });
    }

    private void remove(ServerGamePacketListenerImpl connection) {
        if (connection.isAcceptingMessages() && !reserved())
            connection.send(ClientboundSetPlayerTeamPacket.createRemovePacket(hidden));
    }

    public void clear() {
        sent.keySet().forEach(this::remove);
        sent.clear();
    }
}
