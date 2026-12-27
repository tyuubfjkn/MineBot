package dev.minebot.client;

import net.minecraft.client.input.InputQuirks;
import net.minecraft.client.input.KeyEvent;

final class TestKeys {
    private TestKeys() {}

    static KeyEvent shortcut(int keycode) {
        return new KeyEvent(Character.toUpperCase(keycode), 0, InputQuirks.EDIT_SHORTCUT_KEY_MODIFIER);
    }
}
