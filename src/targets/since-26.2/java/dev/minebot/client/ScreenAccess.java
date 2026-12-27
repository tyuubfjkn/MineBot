package dev.minebot.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;

final class ScreenAccess {
    private ScreenAccess() {}

    static Screen get(Minecraft mc) { return mc.gui.screen(); }
    static void set(Minecraft mc, Screen next) { mc.gui.setScreen(next); }
}
