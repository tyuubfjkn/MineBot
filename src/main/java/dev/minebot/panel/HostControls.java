package dev.minebot.panel;

import dev.minebot.MineBot;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.carpet.CarpetBody;
import dev.minebot.command.AiCommand;
import dev.minebot.display.StatusText;
import dev.minebot.mixin.ListenerConnection;
import dev.minebot.survival.Vitals;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionStage;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** All entry points run on the server thread. Only a local owner can change settings. */
public final class HostControls {
    private HostControls() {}

    public static PanelState snapshot(ServerPlayer player) {
        if (player == null) return null;
        var server = player.level().getServer();
        if (!server.isSameThread()) return null;
        boolean host = !server.isDedicatedServer();
        if (host ? !MineBot.localOwner(player) : !remote(player)) return null;
        var manager = MineBot.sessions(server).orElse(null);
        var entries = new ArrayList<PanelState.Entry>();
        var owner = player.getUUID();
        if (host) {
            if (manager == null)
                return new PanelState(true, server.isPublished(), entries, "Off", "Off", List.of(),
                        MineBot.localJoinPending(player) ? PanelState.Mode.PREPARING : PanelState.Mode.NORMAL);
            manager.registry().localRoster(owner).forEach((id, name) -> {
                try {
                    manager.registry().binding(owner, id);
                    entries.add(entry(manager, id, name));
                } catch (IllegalArgumentException conflict) {
                    entries.add(new PanelState.Entry(name, "Unavailable · Check name or backup", false));
                }
            });
            if (manager.registry().renameOnly(owner))
                return new PanelState(true, server.isPublished(), entries, "Off", "Off", List.of(),
                        PanelState.Mode.RENAME_ONLY);
            try {
                return new PanelState(true, server.isPublished(), entries, manager.workZone().status(player),
                        manager.modelStatus(player), manager.skins().list());
            } catch (IllegalArgumentException disconnected) {
                return null;
            }
        }
        if (manager == null) return null;
        try {
            for (var id : manager.registry().resolve(owner, "all"))
                entries.add(entry(manager, id, manager.registry().displayName(owner, id)));
        } catch (IllegalArgumentException unavailable) {
            return null;
        }
        return entries.isEmpty() ? null : new PanelState(false, false, entries, "", "", List.of());
    }

    private static boolean remote(ServerPlayer player) {
        var server = player.level().getServer();
        if (!server.usesAuthentication() || !server.isUsingWhitelist() || CarpetBody.fake(player)
                || player.isRemoved() || player.hasDisconnected() || player.connection == null
                || player.connection.player != player || !player.connection.isAcceptingMessages()
                || server.getPlayerList().getPlayer(player.getUUID()) != player) return false;
        var link = ((ListenerConnection) player.connection).minebot$connection();
        return link.isConnected() && link.getPacketListener() == player.connection
                && !link.isMemoryConnection() && !CarpetBody.fakeConnection(link);
    }

    private static PanelState.Entry entry(SessionManager manager, BotId id, String name) {
        var body = manager.body(id).orElse(null);
        if (body == null) {
            String status = switch (manager.state(id)) {
                case OFFLINE -> "Offline";
                case JOINING -> "Joining";
                case LEAVING -> "Leaving";
                case ONLINE -> "Unavailable";
            };
            return new PanelState.Entry(name, status, false);
        }
        var slot = manager.task(id).orElse(null);
        if (slot == null) return new PanelState.Entry(name, "Unavailable", false);
        String status = StatusText.details(slot, Vitals.read(body), manager.guard().alert(id).name())
                + manager.requests().status(slot);
        return new PanelState.Entry(name, status, true);
    }

    static boolean samePreview(String shown, String current) {
        return current.startsWith("Preview · ") && current.equals(shown);
    }

    static List<BotId> targets(List<BotId> registered, int index, boolean allowAll) {
        if (allowAll && index == -1) return registered;
        if (index < 0 || index >= registered.size()) throw new IllegalArgumentException("Choose a companion.");
        return List.of(registered.get(index));
    }

    public static void act(ServerPlayer player, String action, int index, String value) {
        if (action == null || !MineBot.localOwner(player)) return;
        if (!action.equals("rename") && !action.equals("stop") && index != 0) return;
        if (action.equals("stop") && index == -1 && MineBot.cancelLocalJoin(player)) {
            tell(player, "Companion join cancelled.");
            return;
        }
        var manager = initialized(player, action.equals("rename"));
        if (manager == null) return;
        var registry = manager.registry();
        var owner = player.getUUID();
        var zone = manager.workZone();
        try {
            switch (action) {
                case "add" -> receipt(player, manager, registry.addLocal(owner), "Nova registered. Use {join} when ready.");
                case "rename", "stop" -> {
                    var targets = targets(List.copyOf(registry.localRoster(owner).keySet()), index, action.equals("stop"));
                    if (action.equals("stop")) {
                        tell(player, AiCommand.stop(manager, owner, targets));
                        return;
                    }
                    var id = targets.getFirst();
                    if (manager.state(id) != SessionManager.State.OFFLINE)
                        throw new IllegalArgumentException("Wait for the companion to leave before renaming.");
                    receipt(player, manager, registry.renameLocal(owner, id,
                            value == null || value.isBlank() ? null : value), "Companion name saved.");
                }
                case "preview" -> zone.preview(player);
                case "confirm" -> {
                    if (!samePreview(value, zone.status(player)))
                        throw new IllegalArgumentException("Work preview changed or expired. Preview again.");
                    zone.confirm(player);
                    tell(player, "Work area active for 10 minutes.");
                }
                case "revoke" -> {
                    zone.revoke();
                    tell(player, "Work area closed.");
                }
                case "disable" -> {
                    manager.disableModel(player);
                    tell(player, "Model disabled.");
                }
                case "test" -> {
                    manager.testModel(player);
                    tell(player, "Testing model connection.");
                }
                default -> { }
            }
        } catch (IllegalArgumentException rejected) {
            tell(player, rejected.getMessage());
        }
    }

    public static void enable(ServerPlayer player, String endpoint, String model, String secret, int limit) {
        if (!MineBot.localOwner(player)) return;
        var manager = initialized(player, false);
        if (manager == null) return;
        manager.enableModel(player, endpoint, model, secret, limit);
        tell(player, "Preparing model for this session.");
    }

    private static SessionManager initialized(ServerPlayer player, boolean rename) {
        var manager = MineBot.sessions(player.level().getServer()).orElse(null);
        if (manager == null) tell(player, "First use /ai MineBot {join} or the saved companion name.");
        else if (!rename && manager.registry().renameOnly(player.getUUID())) {
            tell(player, "Rename the offline companion first.");
            return null;
        }
        return manager;
    }

    private static void tell(ServerPlayer player, String message) {
        if (MineBot.localOwner(player)) player.sendSystemMessage(Component.literal(message));
    }

    private static void receipt(ServerPlayer player, SessionManager manager, CompletionStage<?> write, String success) {
        var server = player.level().getServer();
        long generation = manager.generation();
        write.whenCompleteAsync((result, error) -> {
            if (!server.isSameThread() || MineBot.sessions(server).orElse(null) != manager
                    || generation != manager.generation()) return;
            tell(player, error == null ? success : "Could not save the companion. Check the matching world backup.");
        }, server);
    }
}
