package dev.minebot.client;

import java.util.List;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.C2SPlayChannelEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;

final class ClientApi {
    private ClientApi() {}

    static KeyMapping registerPanelKey(KeyMapping key) {
        // Fabric 1.21.11 has no key context. MineBotClient drains clicks and checks the screen and session each time.
        return KeyBindingHelper.registerKeyBinding(key);
    }

    static void watchChannels() {
        C2SPlayChannelEvents.REGISTER.register((handler, sender, client, channels) ->
                PanelConnection.subscribe(client, handler));
        C2SPlayChannelEvents.UNREGISTER.register((handler, sender, client, channels) ->
                PanelConnection.unsubscribe(client, handler, channels));
    }

    static Screen screen(Minecraft mc) { return ScreenAccess.get(mc); }
    static void setScreen(Minecraft mc, Screen next) { ScreenAccess.set(mc, next); }
    static List<AbstractWidget> widgets(Screen screen) { return Screens.getButtons(screen); }
    static boolean visible(AbstractWidget widget) { return WidgetVisibility.get(widget); }
    static void setVisible(AbstractWidget widget, boolean visible) { WidgetVisibility.set(widget, visible); }
}
