package dev.minebot.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

/** 1.21.11 sends committed characters straight to the masked insertText implementation. */
abstract class SecretInput extends EditBox {
    SecretInput(Font font, int x, int y, int width, int height, Component label) {
        super(font, x, y, width, height, label);
    }
}
