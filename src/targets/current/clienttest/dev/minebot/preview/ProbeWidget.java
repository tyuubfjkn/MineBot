package dev.minebot.preview;

import net.minecraft.client.gui.components.Button;

final class ProbeWidget {
    private ProbeWidget() {}

    static boolean visible(Button button) { return button.isVisible(); }
}
