package dev.minebot.client;

import dev.minebot.panel.PanelState;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

abstract class PanelSurface extends Screen {
    PanelSurface(Component title) { super(title); }

    abstract PanelState state();
    abstract void drawPanel(Canvas canvas, PanelState state);

    @Override public final void extractRenderState(GuiGraphicsExtractor g) {
        var state = state();
        if (state == null) return;
        super.extractRenderState(g);
        drawPanel(new Canvas(g, font), state);
    }

    record Canvas(GuiGraphicsExtractor gui, Font font) {
        void centeredText(Component text, int x, int y, int color) {
            gui.centeredText(font, text, x, y, color);
        }

        void centeredText(FormattedCharSequence text, int x, int y, int color) {
            gui.centeredText(font, text, x, y, color);
        }

        void text(Component text, int x, int y, int color) {
            gui.text(font, text, x, y, color);
        }
    }
}
