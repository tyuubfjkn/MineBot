package dev.minebot.client;

import dev.minebot.mixin.CompositionAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.PreeditEvent;
import net.minecraft.network.chat.Component;

/** Consume IME composition before EditBox can build a plaintext overlay. */
abstract class SecretInput extends EditBox {
    SecretInput(Font font, int x, int y, int width, int height, Component label) {
        super(font, x, y, width, height, label);
    }

    @Override public final boolean preeditUpdated(PreeditEvent event) {
        return preeditUpdated(event, (CompositionAccess) Minecraft.getInstance().keyboardHandler);
    }

    final boolean preeditUpdated(PreeditEvent event, CompositionAccess keyboard) {
        // KeyboardHandler caches the event before dispatch and replays it on focus changes.
        if (event != null) keyboard.minebot$setPreedit(null);
        return true;
    }
}
