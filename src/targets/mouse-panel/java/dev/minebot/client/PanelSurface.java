package dev.minebot.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

abstract class PanelSurface extends PanelRenderer {
    PanelSurface(Component title) { super(title); }

    @Override public final void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        var state = state();
        if (state == null) return;
        super.extractRenderState(g, mouseX, mouseY, partialTick);
        drawPanel(new Canvas(g, font), state);
    }
}
