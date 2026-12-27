package dev.minebot.client;

import dev.minebot.panel.PanelState;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

abstract class PanelRenderer extends Screen {
    PanelRenderer(Component title) { super(title); }

    abstract PanelState state();
    abstract void drawPanel(Canvas canvas, PanelState state);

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
