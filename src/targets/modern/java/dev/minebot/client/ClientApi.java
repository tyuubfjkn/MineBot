package dev.minebot.client;

import java.util.List;
import net.fabricmc.fabric.api.client.networking.v1.ServerboundPlayChannelEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;

final class ClientApi {
    private ClientApi() {}

    static KeyMapping registerPanelKey(KeyMapping key) {
        return PanelKeys.register(key);
    }

    static void watchChannels() {
        ServerboundPlayChannelEvents.REGISTER.register((handler, sender, client, channels) ->
                PanelConnection.subscribe(client, handler));
        ServerboundPlayChannelEvents.UNREGISTER.register((handler, sender, client, channels) ->
                PanelConnection.unsubscribe(client, handler, channels));
    }

    static Screen screen(Minecraft mc) { return ScreenAccess.get(mc); }
    static void setScreen(Minecraft mc, Screen next) { ScreenAccess.set(mc, next); }
    static List<AbstractWidget> widgets(Screen screen) { return Screens.getWidgets(screen); }
    static boolean visible(AbstractWidget widget) { return WidgetVisibility.get(widget); }
    static void setVisible(AbstractWidget widget, boolean visible) { WidgetVisibility.set(widget, visible); }
}
