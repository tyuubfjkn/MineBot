package dev.minebot.client;

import net.minecraft.client.gui.components.AbstractWidget;

final class WidgetVisibility {
    private WidgetVisibility() {}

    static boolean get(AbstractWidget widget) { return widget.isVisible(); }
    static void set(AbstractWidget widget, boolean visible) { widget.setVisible(visible); }
}
