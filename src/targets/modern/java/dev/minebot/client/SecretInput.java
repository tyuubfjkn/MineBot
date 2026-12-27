package dev.minebot.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.PreeditEvent;
import net.minecraft.network.chat.Component;

/** Consume IME composition before EditBox can build a plaintext overlay. */
abstract class SecretInput extends EditBox {
    SecretInput(Font font, int x, int y, int width, int height, Component label) {
        super(font, x, y, width, height, label);
    }

    @Override public final boolean preeditUpdated(PreeditEvent event) { return true; }
}
