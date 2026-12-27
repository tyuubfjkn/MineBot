package dev.minebot.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.PreeditEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** Vanilla layout, rendering, selection and responders only ever receive asterisks. */
final class SecretField extends EditBox {
    private static final int MAX = 4096;
    private String secret = "";
    private int anchor;

    SecretField(Font font, int x, int y, int width, Component label) {
        super(font, x, y, width, 20, label);
        setMaxLength(MAX);
    }

    String secret() { return secret; }

    @Override public void setValue(String value) {
        secret = value.matches("[!-~]{0,4096}") ? value : "";
        super.setValue("*".repeat(secret.length()));
    }

    @Override public void setHighlightPos(int pos) {
        anchor = Math.clamp(pos, 0, getValue().length());
        super.setHighlightPos(anchor);
    }

    @Override public void insertText(String text) {
        int begin = Math.min(getCursorPosition(), anchor);
        int end = Math.max(getCursorPosition(), anchor);
        if (text.length() > MAX - secret.length() + end - begin || !text.matches("[!-~]*")) {
            setValue("");
            return;
        }
        setValue(secret.substring(0, begin) + text + secret.substring(end));
        moveCursorTo(begin + text.length(), false);
    }

    @Override public void deleteCharsToPos(int pos) {
        if (anchor == getCursorPosition()) setHighlightPos(pos);
        insertText("");
    }

    @Override public boolean keyPressed(KeyEvent event) {
        return event.isCopy() || event.isCut() || super.keyPressed(event);
    }

    @Override public boolean preeditUpdated(PreeditEvent event) { return true; }
    @Override protected MutableComponent createNarrationMessage() { return getMessage().copy(); }
}
