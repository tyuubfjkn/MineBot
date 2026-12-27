package dev.minebot.client;

import dev.minebot.panel.PanelState;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

abstract class PanelSurface extends Screen {
    PanelSurface(Component title) { super(title); }

    abstract PanelState state();
    abstract void drawPanel(Canvas canvas, PanelState state);

    @Override public final void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        var state = state();
        if (state == null) return;
        super.render(g, mouseX, mouseY, partialTick);
        drawPanel(new Canvas(g, font), state);
    }

    record Canvas(GuiGraphics gui, Font font) {
        void centeredText(Component text, int x, int y, int color) {
            gui.drawCenteredString(font, text, x, y, color);
        }

        void centeredText(FormattedCharSequence text, int x, int y, int color) {
            gui.drawCenteredString(font, text, x, y, color);
        }

        void text(Component text, int x, int y, int color) {
            gui.drawString(font, text, x, y, color);
        }
    }
}
