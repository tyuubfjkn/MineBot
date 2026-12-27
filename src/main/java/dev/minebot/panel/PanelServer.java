package dev.minebot.panel;

import dev.minebot.panel.PanelProtocol.Subscribe;
import dev.minebot.panel.PanelProtocol.Update;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

public final class PanelServer {
    private static final Map<ServerGamePacketListenerImpl, Subscription> subscribers = new IdentityHashMap<>();
    private static volatile Local local;

    private PanelServer() {}

    public static void init() {
        PayloadTypeRegistry.serverboundPlay().register(Subscribe.TYPE, StreamCodec.unit(Subscribe.INSTANCE));
        PayloadTypeRegistry.clientboundPlay().register(Update.TYPE, Update.CODEC);
        ServerPlayConnectionEvents.INIT.register((handler, server) -> {
            if (!server.isDedicatedServer()) return;
            ServerPlayNetworking.registerReceiver(handler, Subscribe.TYPE, (request, context) -> {
                if (handler.isAcceptingMessages() && context.player().connection == handler)
                    subscribers.computeIfAbsent(handler, ignored -> new Subscription());
            });
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.isDedicatedServer()) publishRemote(server);
            else publishLocal(server);
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            subscribers.remove(handler);
            var current = local;
            if (current != null && current.handler == handler) local = null;
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            if (server.isDedicatedServer()) subscribers.clear();
            else local = null;
        });
    }

    private static void publishRemote(MinecraftServer server) {
        if (subscribers.isEmpty()) return;
        for (var player : server.getPlayerList().getPlayers()) {
            var handler = player.connection;
            var subscription = subscribers.get(handler);
            if (subscription == null || handler.player != player || !handler.isAcceptingMessages()) continue;
            if (!ServerPlayNetworking.canSend(handler, Update.TYPE)) {
                subscription.change(null);
                continue;
            }
            var update = subscription.change(HostControls.snapshot(player));
            if (update != null) ServerPlayNetworking.send(player, update);
        }
    }

    static final class Subscription {
        private Update last = Update.CLEAR;

        Update change(PanelState state) {
            var next = Update.from(state);
            if (next.equals(last)) return null;
            last = next;
            return next;
        }
    }

    /** Never expose a mutable world object to the client. Replace the session on authority changes. */
    private static final class Local {
        final MinecraftServer server;
        final ServerPlayer owner;
        final ServerGamePacketListenerImpl handler;
        volatile PanelState state;

        Local(MinecraftServer server, ServerPlayer owner, PanelState state) {
            this.server = server;
            this.owner = owner;
            this.handler = owner.connection;
            this.state = state;
        }
    }

    private static void publishLocal(MinecraftServer server) {
        var profile = server.getSingleplayerProfile();
        var player = profile == null ? null : server.getPlayerList().getPlayer(profile.id());
        var state = player == null ? null : HostControls.snapshot(player);
        var current = local;
        if (state == null || !state.host()) local = null;
        else if (current == null || current.server != server || current.owner != player
                || current.handler != player.connection || current.state.lan() != state.lan())
            local = new Local(server, player, state);
        else current.state = state;
    }

    public static PanelState localState(MinecraftServer server) {
        var current = local;
        return current != null && current.server == server ? current.state : null;
    }

    public static boolean onHost(MinecraftServer server, BooleanSupplier connected, Consumer<ServerPlayer> action) {
        var session = local;
        if (session == null || session.server != server) return false;
        server.execute(() -> {
            if (!server.isSameThread() || session != local || !connected.getAsBoolean()) return;
            publishLocal(server);
            if (session != local) return;
            action.accept(session.owner);
            publishLocal(server);
        });
        return true;
    }
}
