package dev.minebot.client;

import dev.minebot.panel.PanelProtocol;
import dev.minebot.panel.PanelProtocol.Subscribe;
import dev.minebot.panel.PanelProtocol.Update;
import dev.minebot.panel.PanelServer;
import dev.minebot.panel.PanelState;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ServerboundPlayChannelEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.server.level.ServerPlayer;

public final class PanelConnection {
    private static volatile ClientPacketListener current;
    private static Remote remote;

    private PanelConnection() {}

    public static void init() {
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            clear();
            current = handler;
            subscribe(client, handler);
        });
        ServerboundPlayChannelEvents.REGISTER.register((handler, sender, client, channels) ->
                subscribe(client, handler));
        ServerboundPlayChannelEvents.UNREGISTER.register((handler, sender, client, channels) -> {
            if (handler != current || !channels.contains(Subscribe.TYPE.id()) || remote == null) return;
            clear();
            if (handler == client.getConnection()) ClientPlayNetworking.unregisterReceiver(Update.TYPE.id());
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            if (current == handler) {
                current = null;
                clear();
            }
        });
    }

    private static void subscribe(Minecraft client, ClientPacketListener handler) {
        if (current != handler || client.getConnection() != handler || handler.getConnection().isMemoryConnection()
                || remote != null) return;
        PanelProtocol.subscribe(ClientPlayNetworking.getSendable(), () -> {
            var receiver = new Remote();
            if (ClientPlayNetworking.registerReceiver(Update.TYPE, (update, context) -> receiver.receive(update))) {
                remote = receiver;
                ClientPlayNetworking.send(Subscribe.INSTANCE);
            }
        });
    }

    private static void clear() {
        if (remote != null) remote.close();
        remote = null;
    }

    public static PanelState state() {
        var client = Minecraft.getInstance();
        var handler = client.getConnection();
        if (handler == null || handler != current || !handler.isAcceptingMessages()) return null;
        if (handler.getConnection().isMemoryConnection()) return PanelServer.localState(client.getSingleplayerServer());
        return remote == null ? null : remote.state();
    }

    /** Return true if queued. The server revalidates the original connection and host before applying the action. */
    public static boolean onHost(ClientPacketListener expected, Consumer<ServerPlayer> action) {
        var client = Minecraft.getInstance();
        if (expected == null || expected != current || client.getConnection() != expected
                || !expected.isAcceptingMessages() || !expected.getConnection().isMemoryConnection()) return false;
        return PanelServer.onHost(client.getSingleplayerServer(), () -> current == expected, action);
    }

    /** Each registration captures its own receiver so delayed packets cannot update a new session. */
    static final class Remote {
        private PanelState state;
        private boolean closed;

        void receive(Update update) { if (!closed) state = update.state(); }
        PanelState state() { return state; }
        void close() { closed = true; state = null; }
    }
}
