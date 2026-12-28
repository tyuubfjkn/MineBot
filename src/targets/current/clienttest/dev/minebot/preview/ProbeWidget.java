package dev.minebot.preview;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.input.KeyEvent;

final class ProbeWidget {
    private ProbeWidget() {}

    static void press(Button button) { button.onPress(new KeyEvent(257, 0, 0, false)); }
    static boolean visible(Button button) { return button.isVisible(); }
}
