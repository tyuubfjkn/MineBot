package dev.minebot.client;

import dev.minebot.panel.HostControls;
import dev.minebot.panel.PanelState;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;

/** Selection changes display only. The sole world action always stops the authenticated owner's group. */
final class MineBotScreen extends PanelPage {
    private int slot;
    private boolean help;
    private Button previous, next, stop;

    MineBotScreen(ClientPacketListener session, Screen parent) {
        super(session, parent, "title");
    }

    @Override void populate(PanelState state) {
        previous = button(0, 55, 52, label("previous"), () -> select(-1));
        next = button(248, 55, 52, label("next"), () -> select(1));
        stop = button(0, 173, 178, label("stop_all"), this::stopAll);
        button(182, 173, 118, label("help"), () -> help = !help);
        button(0, 206, 300, label("back"), this::onClose);
        update(state);
    }

    private void select(int step) {
        var current = state();
        if (current != null && !current.entries().isEmpty())
            slot = Math.floorMod(slot + step, current.entries().size());
    }

    private void stopAll() {
        var current = state();
        if (!PanelActions.canStop(current)) return;
        if (current.host()) {
            // Queue before lifting a real single-player pause.
            if (PanelConnection.onHost(session, null, HostControls::emergency)) ClientApi.setScreen(minecraft, null);
            return;
        }
        String command = PanelActions.remoteStop(current);
        if (command != null && state() != null) {
            session.sendCommand(command);
            ClientApi.setScreen(minecraft, null);
        }
    }

    private void update(PanelState state) {
        if (slot >= state.entries().size()) slot = 0;
        previous.active = next.active = state.entries().size() > 1;
        stop.active = PanelActions.canStop(state);
    }

    @Override public void tick() {
        super.tick();
        var current = state();
        if (current != null) update(current);
    }

    @Override void draw(Canvas g, PanelState state) {
        update(state);
        int count = state.entries().size();
        int alerts = state.alerts();
        g.centeredText(label("counts", state.online(), count, alerts), width / 2, top + 35,
                alerts == 0 ? 0xff93e4b8 : 0xffffcf71);
        if (count == 0) {
            g.centeredText(label(state.preparing() ? "preparing" : "empty"), width / 2, top + 61, 0xffdddddd);
            lines(g, font.split(label("first"), 296), 88, 2);
        } else {
            var entry = state.entries().get(slot);
            var name = font.plainSubstrByWidth(entry.name(), 116);
            if (!name.equals(entry.name())) name += "…";
            g.centeredText(label("select", slot + 1, count, name), width / 2, top + 61,
                    entry.alert() ? 0xffffcf71 : 0xffffffff);
            lines(g, font.split(label(entry.online() ? "online" : "offline", entry.status()), 296), 88, 3);
        }
        if (help) lines(g, font.split(label(state.online() == 0 ? "help.offline" : "help.text"), 296), 127, 4);
    }
}
