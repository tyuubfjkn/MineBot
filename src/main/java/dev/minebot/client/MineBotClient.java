package dev.minebot.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.minebot.panel.PanelServer;
import dev.minebot.panel.PanelState;
import java.util.List;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;

public final class MineBotClient implements ClientModInitializer {
    @Override public void onInitializeClient() {
        PanelConnection.init();
        var open = ClientApi.registerPanelKey(new KeyMapping("key.minebot.panel",
                InputConstants.UNKNOWN.getValue(), KeyMapping.Category.MISC));
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            var connection = mc.getConnection();
            if (connection != null && mc.hasSingleplayerServer() && ClientApi.screen(mc) == null
                    && connection.getConnection().isMemoryConnection()) {
                var request = PanelServer.takeSetup(mc.getSingleplayerServer());
                if (request != null && current(mc, connection) != null)
                    ClientApi.setScreen(mc, new ModelScreen(connection, request));
            }
            while (open.consumeClick()) {
                var session = mc.getConnection();
                if (ClientApi.screen(mc) == null && current(mc, session) != null)
                    ClientApi.setScreen(mc, new MineBotScreen(session, null));
            }
        });
        ScreenEvents.AFTER_INIT.register((mc, screen, width, height) -> {
            if (!(screen instanceof PauseScreen pause) || !pause.showsPauseMenu()) return;
            var session = mc.getConnection();
            if (current(mc, session) == null) return;
            var widgets = ClientApi.widgets(screen);
            var area = pauseSlot(widgets, width, height);
            if (area == null) return;
            var button = Button.builder(Component.literal("MineBot"), b -> {
                if (ClientApi.screen(mc) == screen && current(mc, session) != null)
                    ClientApi.setScreen(mc, new MineBotScreen(session, pause));
            }).bounds(area.left(), area.top(), area.width(), area.height()).build();
            widgets.add(button);
            ScreenEvents.beforeTick(screen).register(s -> ClientApi.setVisible(button, current(mc, session) != null));
        });
    }

    static ScreenRectangle pauseSlot(List<AbstractWidget> widgets, int width, int height) {
        for (int y = 6; y + 20 <= height; y += 24) {
            for (int x : new int[]{6, width - 78}) {
                var area = new ScreenRectangle(x, y, 72, 20);
                if (widgets.stream().noneMatch(w -> ClientApi.visible(w) && area.overlaps(w.getRectangle()))) return area;
            }
        }
        return null;
    }

    static PanelState current(Minecraft mc, ClientPacketListener session) {
        if (session == null || mc.player == null || mc.player.connection != session
                || !session.getConnection().isConnected()) return null;
        boolean memory = session.getConnection().isMemoryConnection();
        if (memory != mc.hasSingleplayerServer()) return null;
        var state = PanelConnection.state();
        return PanelActions.allowed(session, mc.getConnection(), state, memory) ? state : null;
    }
}
