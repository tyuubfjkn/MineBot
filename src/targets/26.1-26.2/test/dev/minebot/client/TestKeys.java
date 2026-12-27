package dev.minebot.client;

import net.minecraft.client.input.InputQuirks;
import net.minecraft.client.input.KeyEvent;

final class TestKeys {
    private TestKeys() {}

    static KeyEvent shortcut(int keycode) {
        // These versions identify copy and cut by their uppercase GLFW key codes.
        return new KeyEvent(Character.toUpperCase(keycode), 0, InputQuirks.EDIT_SHORTCUT_KEY_MODIFIER);
    }
}
