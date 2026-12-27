package dev.minebot.client;

import dev.minebot.panel.HostControls;
import dev.minebot.panel.PanelState;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** Shared 300 x 226 layout fits the smallest vanilla GUI (320 x 240). */
abstract class PanelPage extends Screen {
    final ClientPacketListener session;
    final Screen parent;
    int left, top;
    private boolean lan;
    private boolean initialized;
    private boolean invalidated;

    PanelPage(ClientPacketListener session, Screen parent, String title) {
        super(label(title));
        this.session = session;
        this.parent = parent;
    }

    static Component label(String key, Object... args) {
        return Component.translatable("minebot." + key, args);
    }

    final PanelState state() {
        if (invalidated) return null;
        var state = MineBotClient.current(minecraft, session);
        if (state == null || initialized && state.lan() != lan) invalidated = true;
        return invalidated ? null : state;
    }

    @Override protected final void init() {
        left = (width - 300) / 2;
        top = (height - 226) / 2;
        var state = state();
        if (state == null) return;
        initialized = true;
        lan = state.lan();
        populate(state);
    }

    abstract void populate(PanelState state);

    @Override public void tick() {
        if (state() == null && minecraft.gui.screen() == this) minecraft.gui.setScreen(null);
    }

    @Override public void onClose() {
        if (minecraft.gui.screen() == this) minecraft.gui.setScreen(state() == null ? null : parent);
    }

    final Button button(int x, int y, int w, Component text, Runnable action) {
        return addRenderableWidget(Button.builder(text, b -> {
            if (minecraft.gui.screen() == this && children().contains(b)
                    && state() != null && b.active && b.isVisible()) action.run();
        }).bounds(left + x, top + y, w, 20).build());
    }

    final EditBox input(int x, int y, int w, int max, String key) {
        var box = addRenderableWidget(new EditBox(font, left + x, top + y, w, 20, label(key)));
        box.setHint(label(key));
        box.setMaxLength(max);
        return box;
    }

    final void host(String action, int index, String value) {
        var current = state();
        if (current == null || !current.host()) return;
        // Queue urgent controls on the server before dismissing a real pause.
        if (PanelConnection.onHost(session, player -> HostControls.act(player, action, index, value))
                && !action.equals("preview")) minecraft.gui.setScreen(null);
    }

    final void lines(GuiGraphicsExtractor g, List<FormattedCharSequence> lines, int y, int max) {
        for (int i = 0; i < Math.min(max, lines.size()); i++) {
            g.centeredText(font, lines.get(i), width / 2, top + y + 11 * i, 0xfff0f0f0);
        }
    }

    @Override public void extractRenderState(GuiGraphicsExtractor g) {
        var state = state();
        if (state == null) return;
        super.extractRenderState(g);
        g.centeredText(font, title, width / 2, top, 0xffffffff);
        String mode = state.lan() ? "lan" : minecraft.isPaused() ? "paused" : "running";
        g.centeredText(font, label(mode), width / 2, top + 14, 0xffffcf71);
        draw(g, state);
    }

    abstract void draw(GuiGraphicsExtractor g, PanelState state);
}
