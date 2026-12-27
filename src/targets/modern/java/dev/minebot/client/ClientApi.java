package dev.minebot.client;

import java.util.List;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingContext;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ServerboundPlayChannelEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;

final class ClientApi {
    private ClientApi() {}

    static KeyMapping registerPanelKey(KeyMapping key) {
        return KeyMappingHelper.registerKeyMapping(key, new KeyMappingContext() {
            @Override public boolean isActive(Minecraft mc) {
                return KeyMappingContext.IN_GAME.isActive(mc) && MineBotClient.current(mc, mc.getConnection()) != null;
            }
            @Override public boolean conflicts(KeyMappingContext other) {
                return other == this || KeyMappingContext.IN_GAME.conflicts(other);
            }
        });
    }

    static void watchChannels() {
        ServerboundPlayChannelEvents.REGISTER.register((handler, sender, client, channels) ->
                PanelConnection.subscribe(client, handler));
        ServerboundPlayChannelEvents.UNREGISTER.register((handler, sender, client, channels) ->
                PanelConnection.unsubscribe(client, handler, channels));
    }

    static Screen screen(Minecraft mc) { return mc.gui.screen(); }
    static void setScreen(Minecraft mc, Screen next) { mc.gui.setScreen(next); }
    static List<AbstractWidget> widgets(Screen screen) { return Screens.getWidgets(screen); }
    static boolean visible(AbstractWidget widget) { return WidgetVisibility.get(widget); }
    static void setVisible(AbstractWidget widget, boolean visible) { WidgetVisibility.set(widget, visible); }
}
