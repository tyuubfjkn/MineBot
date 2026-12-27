package dev.minebot.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.minebot.panel.PanelState;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingContext;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;

public final class MineBotClient implements ClientModInitializer {
    @Override public void onInitializeClient() {
        PanelConnection.init();
        var open = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.minebot.panel",
                InputConstants.UNKNOWN.getValue(), KeyMapping.Category.MISC), new KeyMappingContext() {
            @Override public boolean isActive(Minecraft mc) {
                return KeyMappingContext.IN_GAME.isActive(mc) && current(mc, mc.getConnection()) != null;
            }
            @Override public boolean conflicts(KeyMappingContext other) {
                return other == this || KeyMappingContext.IN_GAME.conflicts(other);
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (open.consumeClick()) {
                var session = mc.getConnection();
                if (mc.gui.screen() == null && current(mc, session) != null)
                    mc.gui.setScreen(new MineBotScreen(session, null));
            }
        });
        ScreenEvents.AFTER_INIT.register((mc, screen, width, height) -> {
            if (!(screen instanceof PauseScreen pause) || !pause.showsPauseMenu()) return;
            var session = mc.getConnection();
            if (current(mc, session) == null) return;
            var widgets = Screens.getWidgets(screen);
            for (int y = 6; y + 20 <= height; y += 24) {
                for (int x : new int[]{6, width - 78}) {
                    var area = new ScreenRectangle(x, y, 72, 20);
                    if (widgets.stream().anyMatch(w -> w.isVisible() && area.overlaps(w.getRectangle()))) continue;
                    var button = Button.builder(Component.literal("MineBot"), b -> {
                        if (mc.gui.screen() == screen && current(mc, session) != null)
                            mc.gui.setScreen(new MineBotScreen(session, pause));
                    }).bounds(x, y, 72, 20).build();
                    widgets.add(button);
                    ScreenEvents.beforeTick(screen).register(s -> button.setVisible(current(mc, session) != null));
                    return;
                }
            }
        });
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
