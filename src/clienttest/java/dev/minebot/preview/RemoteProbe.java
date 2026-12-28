package dev.minebot.preview;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.suggestion.Suggestions;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;

/** The launcher supplies a fresh game directory and Quick Play connection to a private vanilla server. */
public final class RemoteProbe implements ClientModInitializer {
    private Path root;
    private int port;
    private long started;
    private ClientPacketListener session;
    private CompletableFuture<Suggestions> commands;
    private PauseScreen menu;
    private boolean ended;

    @Override
    public void onInitializeClient() {
        if (!"remote".equals(System.getProperty("minebot.probe"))) return;
        root = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
        if (!marked()) return;
        port = Integer.getInteger("minebot.remote.port", -1);
        started = System.nanoTime();
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private boolean marked() {
        return Files.isRegularFile(root.resolve(".minebot-probe"), LinkOption.NOFOLLOW_LINKS);
    }

    private void tick(Minecraft mc) {
        if (ended) return;
        String result;
        try {
            String failure = inspect(mc);
            if (failure == null) return;
            result = failure.isEmpty() ? "REMOTE_PROBE_PASS remote" : "REMOTE_PROBE_FAIL remote " + failure;
        } catch (Exception failure) {
            result = "REMOTE_PROBE_FAIL remote " + failure.getClass().getSimpleName();
        }
        ended = true;
        System.out.println(result);
        mc.stop();
    }

    /** A null result waits for another tick. An empty result completes the probe without a failure. */
    private String inspect(Minecraft mc) throws ReflectiveOperationException {
        if (!marked() || !mc.gameDirectory.toPath().toAbsolutePath().normalize().equals(root))
            return "unexpected game directory";
        if (port < 1 || port > 65535) return "invalid fixture port";
        if (!FabricLoader.getInstance().isModLoaded("minebot")) return "MineBot client required";
        if (mc.hasSingleplayerServer() || mc.getSingleplayerServer() != null) return "unexpected local server";
        if (System.nanoTime() - started > 180_000_000_000L)
            return commands == null ? "join timeout" : "command or pause timeout";

        var listener = mc.getConnection();
        if (session != null && (listener != session || mc.level == null || mc.player == null))
            return "lost session";
        if (listener == null) return null;
        var connection = listener.getConnection();
        if (connection.isMemoryConnection() || !connection.isConnected()
                || !(connection.getRemoteAddress() instanceof InetSocketAddress peer) || peer.isUnresolved()
                || !"127.0.0.1".equals(peer.getAddress().getHostAddress()) || peer.getPort() != port)
            return "unexpected peer";
        if (mc.level == null || mc.player == null) return null;
        session = listener;
        if (mc.player.connection != session || !session.isAcceptingMessages()) return "inactive session";
        // The panel subscribes only after registering its update receiver. Check both sides of negotiation.
        if (ClientPlayNetworking.getSendable().stream().anyMatch(id -> id.getNamespace().equals("minebot"))
                || ClientPlayNetworking.getReceived().stream().anyMatch(id -> id.getNamespace().equals("minebot")))
            return "unexpected MineBot channel";
        if (commands == null) {
            // An unfocused window can already show the reduced pause screen during Quick Play.
            var screen = ProbeApi.screen(mc);
            if (mc.player.tickCount < 20 || ProbeApi.hasOverlay(mc)
                    || (screen != null && !(screen instanceof PauseScreen))) return null;
            var input = new StringReader("/");
            input.skip();
            commands = CommandProbeApi.client(listener, input);
            return null;
        }
        if (menu == null) {
            if (!commands.isDone()) return null;
            var roots = commands.join().getList().stream().map(item -> item.apply("/")).toList();
            if (!roots.contains("/help")) return "missing vanilla commands";
            if (roots.contains("/minebot") || roots.contains("/ai")) return "unexpected MineBot command";
            menu = new PauseScreen(true);
            ProbeApi.show(mc, menu);
            return null;
        }
        if (ProbeApi.screen(mc) != menu || !menu.showsPauseMenu()) return "pause menu unavailable";
        var buttons = menu.children().stream().filter(Button.class::isInstance).map(Button.class::cast).toList();
        if (buttons.stream().noneMatch(ProbeWidget::visible)) return "empty pause menu";
        String stop = Component.translatable("minebot.stop_all").getString();
        for (var button : buttons) {
            String caption = button.getMessage().getString();
            if ("MineBot".equals(caption) || stop.equals(caption)) return "unexpected MineBot button";
        }
        if (Class.forName("dev.minebot.client.PanelConnection").getMethod("state").invoke(null) != null)
            return "unexpected panel state";
        if (!Files.notExists(root.resolve("minebot-data"), LinkOption.NOFOLLOW_LINKS)
                || !Files.notExists(FabricLoader.getInstance().getConfigDir().resolve("minebot"), LinkOption.NOFOLLOW_LINKS))
            return "unexpected MineBot storage";
        return "";
    }
}
