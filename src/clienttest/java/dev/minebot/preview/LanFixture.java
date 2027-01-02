package dev.minebot.preview;

import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.portal.TeleportTransition;

/** Server-thread-only guest. Vanilla player placement and disconnect, no login service or socket. */
final class LanFixture {
    private ServerPlayer guest;
    private GuestLink link;
    private UUID lastJoin;
    private UUID lastLeave;

    void joined(ServerPlayer player) { lastJoin = player.getUUID(); }
    void left(ServerPlayer player) { lastLeave = player.getUUID(); }
    boolean isVisitor(ServerPlayer player) { return guest == player; }
    boolean visiting() { return guest != null; }

    // Reflect only the public in-process panel boundary. The probe is packaged separately.
    private static Class<?> controls() throws ReflectiveOperationException {
        return Class.forName("dev.minebot.panel.HostControls");
    }

    private static Object panel(ServerPlayer player) throws ReflectiveOperationException {
        return controls().getMethod("snapshot", ServerPlayer.class).invoke(null, player);
    }

    private static Object zone(ServerPlayer host) throws ReflectiveOperationException {
        Object manager = ((Optional<?>) Class.forName("dev.minebot.MineBot").getMethod("sessions", MinecraftServer.class)
                .invoke(null, host.level().getServer())).orElseThrow();
        return manager.getClass().getMethod("workZone").invoke(manager);
    }

    static String work(ServerPlayer host) throws ReflectiveOperationException {
        var area = zone(host);
        return (String) area.getClass().getMethod("status", ServerPlayer.class).invoke(area, host);
    }

    static void allowWork(ServerPlayer host) throws ReflectiveOperationException {
        check(work(host).equals("Off"), "work permit carried across worlds");
        var area = zone(host);
        area.getClass().getMethod("preview", ServerPlayer.class).invoke(area, host);
        check(work(host).startsWith("Preview"), "work preview missing");
        area.getClass().getMethod("confirm", ServerPlayer.class).invoke(area, host);
        check(work(host).startsWith("Active"), "work permit missing");
    }

    static void verifyWaiting(ServerPlayer host) {
        try {
            var state = panel(host);
            check(work(host).equals("Off"), "work permit survived pre-publication");
            var entries = (List<?>) state.getClass().getMethod("entries").invoke(state);
            var entry = entries.getFirst();
            check(entries.size() == 1 && (boolean) entry.getClass().getMethod("online").invoke(entry)
                    && entry.getClass().getMethod("status").invoke(entry).toString().contains("Waiting"),
                    "original companion did not enter waiting state immediately");
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("host panel unavailable", failure);
        }
    }

    void join(ServerPlayer host, String name) throws ReflectiveOperationException {
        var server = (IntegratedServer) host.level().getServer();
        check(!server.isPublished() && server.isSameThread() && guest == null, "unsafe guest fixture");
        var profile = new GameProfile(UUID.randomUUID(), name);
        guest = new ServerPlayer(server, server.overworld(), profile, ClientInformation.createDefault());
        guest.snapTo(host.position().add(0, 0, 4), 0, 0);
        link = new GuestLink();
        server.getPlayerList().placeNewPlayer(link, guest, CommonListenerCookie.createInitial(profile, false));
        guest.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        check(guest.getUUID().equals(lastJoin) && !link.isMemoryConnection() && link.isConnected()
                && server.getPlayerList().getPlayer(guest.getUUID()) == guest && guest.connection.isAcceptingMessages(),
                "guest did not join via the normal callback");
        check(guest.permissions().hasPermission(Permissions.COMMANDS_MODERATOR), "guest cheats unavailable");
        check(panel(guest) == null, "guest acquired host controls");
        for (String tail : List.of("config work preview", "bot rename MineBot Stolen", "admin limit " + host.nameAndId().name() + " 0",
                "config model setup", "command stop all"))
            guest.connection.handleChatCommand(new ServerboundChatCommandPacket("minebot " + tail));
        check(Class.forName("dev.minebot.panel.PanelServer").getMethod("takeSetup", MinecraftServer.class)
                .invoke(null, server) == null, "guest requested host model setup");
        check(work(host).equals("Off"), "guest opened work area");
        // Positive control through the exact same command packet path as the denied order.
        guest.connection.handleChatCommand(new ServerboundChatCommandPacket("give @s minecraft:apple 1"));
    }

    void visitNether(ServerPlayer host, TeleportTransition transfer) throws ReflectiveOperationException {
        allowWork(host);
        check(guest.teleport(transfer) != null && guest.level() != host.level(), "guest transfer rejected");
        check(work(host).startsWith("Active"), "visitor changed dimension and revoked host work");
        var area = zone(host);
        area.getClass().getMethod("revoke").invoke(area);
    }

    void leave(MinecraftServer server) {
        check(server.getPlayerList().getPlayer(guest.getUUID()) == guest
                && guest.getInventory().countItem(Items.APPLE) == 1, "guest lost access to vanilla commands");
        check(!link.privateNotice, "guest received owner's private conflict or status message");
        guest.connection.onDisconnect(new DisconnectionDetails(Component.literal("Test visitor left")));
        link.channel.finishAndReleaseAll();
        check(guest.getUUID().equals(lastLeave) && server.getPlayerList().getPlayer(guest.getUUID()) == null,
                "missing guest leave callback");
        guest = null;
        link = null;
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }

    private static final class GuestLink extends Connection {
        final EmbeddedChannel channel;
        private PacketListener listener;
        private boolean privateNotice;

        GuestLink() {
            super(PacketFlow.SERVERBOUND);
            channel = new EmbeddedChannel(this);
        }

        @Override public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> info, T listener) {
            this.listener = listener;
        }

        @Override public PacketListener getPacketListener() { return listener; }

        @Override public void send(Packet<?> packet, ChannelFutureListener callback, boolean flush) {
            if (packet instanceof ClientboundSystemChatPacket chat) {
                var text = chat.content().getString();
                privateNotice |= text.contains("identity conflict") || text.contains("HP ");
            }
        }
    }
}
