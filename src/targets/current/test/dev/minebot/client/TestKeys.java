package dev.minebot.client;

import net.minecraft.client.input.InputQuirks;
import net.minecraft.client.input.KeyEvent;

final class TestKeys {
    private TestKeys() {}

    static KeyEvent shortcut(int keycode) {
        return new KeyEvent(0, keycode, InputQuirks.EDIT_SHORTCUT_KEY_MODIFIER, false);
    }
}
