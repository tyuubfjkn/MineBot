package dev.minebot.panel;

import dev.minebot.MineBot;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.CommandAccess;
import dev.minebot.command.MineBotCommand;
import dev.minebot.display.StatusText;
import dev.minebot.mixin.ListenerConnection;
import dev.minebot.model.ModelClient;
import dev.minebot.survival.Vitals;
import dev.minebot.task.Outcome;
import dev.minebot.world.ActionGuard;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** All entry points run on the server thread. Only a local owner can change settings. */
public final class HostControls {
    private HostControls() {}

    public static PanelState snapshot(ServerPlayer player) {
        if (player == null) return null;
        var server = player.level().getServer();
        if (!server.isSameThread() || !CommandAccess.eligible(player)) return null;
        boolean host = !server.isDedicatedServer();
        var link = ((ListenerConnection) player.connection).minebot$connection();
        if (!link.isConnected() || link.getPacketListener() != player.connection || host != link.isMemoryConnection())
            return null;
        var manager = MineBot.sessions(server).orElse(null);
        var entries = new ArrayList<PanelState.Entry>();
        var owner = player.getUUID();
        if (manager == null) return host ? new PanelState(true, server.isPublished(), List.of(),
                MineBot.localJoinPending(player), "Off", 0) : null;

        var registry = manager.registry();
        var localNames = host ? registry.localRoster(owner) : null;
        for (var id : registry.roster(owner)) {
            try {
                String name = registry.displayName(owner, id);
                entries.add(entry(manager, id, name, owner));
            } catch (IllegalArgumentException unavailable) {
                // A local conflict can still be repaired by the authenticated host using rename.
                if (localNames != null && localNames.containsKey(id))
                    entries.add(new PanelState.Entry(localNames.get(id), "Unavailable", false, true));
            }
        }
        if (!host) return entries.isEmpty() ? null : PanelState.remote(entries);
        try {
            return new PanelState(true, server.isPublished(), entries, MineBot.localJoinPending(player) || manager.creating(owner),
                    manager.modelStatus(player), manager.modelLimit());
        } catch (IllegalArgumentException disconnected) {
            return null;
        }
    }

    private static PanelState.Entry entry(SessionManager manager, BotId id, String name, UUID owner) {
        var body = manager.body(id).orElse(null);
        var inactive = manager.inactiveReason(owner, id);
        if (inactive.isPresent())
            return new PanelState.Entry(name, inactive.get(), body != null, !inactive.get().equals("queued"));
        if (body == null) {
            String status = switch (manager.state(id)) {
                case OFFLINE -> "Offline";
                case JOINING -> "Joining";
                case LEAVING -> "Leaving";
                default -> "Unavailable";
            };
            return new PanelState.Entry(name, status, false, status.equals("Unavailable"));
        }
        var slot = manager.task(id).orElse(null);
        if (slot == null) return new PanelState.Entry(name, "Unavailable", false, true);
        var values = Vitals.read(body);
        var alert = manager.guard().alert(id);
        var state = slot.outcome().state();
        boolean needsHelp = alert != ActionGuard.Alert.NONE || values.lowHealth() || slot.pause().isPresent()
                || state == Outcome.State.BLOCKED || state == Outcome.State.FAILED;
        String status = StatusText.details(slot, values, alert.name()) + manager.agents().status(id);
        return new PanelState.Entry(name, status, true, needsHelp);
    }

    public static void emergency(ServerPlayer player) {
        if (player != null && MineBot.localOwner(player)) MineBotCommand.emergency(player);
    }

    public static void enable(ServerPlayer player, String endpoint, String model, String secret, int limit) {
        enable(player, endpoint, model, secret, limit, null);
    }

    public static void enable(ServerPlayer player, String endpoint, String model, String secret, int limit,
                              ModelClient.Settings reuse) {
        if (player == null || !MineBot.localOwner(player)) return;
        var manager = MineBot.sessions(player.level().getServer()).orElse(null);
        if (manager == null) return;
        try {
            manager.enableModel(player, endpoint, model, secret, limit, reuse);
            player.sendSystemMessage(Component.literal("Preparing model for this session."));
        } catch (IllegalArgumentException invalid) {
            player.sendSystemMessage(Component.literal("Check the model settings and request limit."));
        }
    }
}
