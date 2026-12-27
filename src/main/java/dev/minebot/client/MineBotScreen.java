package dev.minebot.client;

import dev.minebot.panel.PanelProtocol;
import dev.minebot.panel.PanelState;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;

final class MineBotScreen extends PanelPage {
    private enum Page { HOME, APPEARANCE, WORK }

    private Page page = Page.HOME;
    private int slot, skin;
    private PanelState shown;
    private EditBox name;
    private Button preview, confirm;
    private String displayedWork = "";
    private int pending;

    MineBotScreen(ClientPacketListener session, Screen parent) {
        super(session, parent, "title");
    }

    @Override void populate(PanelState state) {
        shown = state;
        name = null;
        if (slot >= state.entries().size()) slot = 0;
        if (skin >= state.skins().size()) skin = 0;
        if (!state.host() || state.entries().isEmpty()) page = Page.HOME;
        switch (page) {
            case HOME -> home(state);
            case APPEARANCE -> appearance(state);
            case WORK -> work();
        }
        button(0, 206, 300, label("back"), this::onClose);
    }

    private void home(PanelState state) {
        boolean first = state.entries().isEmpty();
        boolean preparing = state.host() && state.mode() == PanelState.Mode.PREPARING;
        boolean ready = !first && state.mode() == PanelState.Mode.NORMAL;
        if (preparing) {
            button(0, 32, 300, label("preparing"), () -> {}).active = false;
        } else if (first) {
            name = input(0, 32, 300, 64, "name");
            name.setValue("MineBot");
        } else {
            var entry = state.entries().get(slot);
            int count = state.entries().size();
            var select = button(0, 32, 300, label("select", slot + 1, count, entry.name()), () -> {
                slot = (slot + 1) % count;
                rebuildWidgets();
            });
            select.active = count > 1;
        }
        boolean online = !first && state.entries().get(slot).online();
        boolean canOrder = !first && PanelActions.canOrder(state, state.entries().get(slot).name());
        String sessionAction = online ? "leave" : "join";
        var summon = button(0, 84, 148, label(sessionAction), () -> order(sessionAction, ""));
        if (name != null) name.setResponder(value -> summon.active = PanelActions.canOrder(state, value));
        else summon.active = canOrder;
        button(152, 84, 148, label("status"), () -> order("status", "")).active = canOrder;
        button(0, 108, 148, label("follow"), () -> order("follow", "")).active = online && canOrder;
        button(152, 108, 148, label("wait"), () -> order("wait", "")).active = online && canOrder;
        button(0, 132, 148, label("stop"), () -> {
            if (state.host()) host("stop", slot, "");
            else order("stop", "");
        }).active = ready;
        button(152, 132, 148, label("stop_all"), () -> {
            if (state.host()) host("stop", -1, "");
            else send("ai all {stop}");
        }).active = preparing || ready;
        if (!state.host()) return;
        button(0, 156, 148, label("appearance"), () -> show(Page.APPEARANCE)).active = !first && (!online || canOrder);
        button(152, 156, 148, label("add"), () -> host("add", 0, "")).active = ready && state.entries().size() == 1;
        button(0, 180, 148, label("work"), () -> show(Page.WORK)).active = ready;
        button(152, 180, 148, label("model"), () -> minecraft.gui.setScreen(new ModelScreen(session, this)))
                .active = ready;
    }

    private void appearance(PanelState state) {
        name = input(0, 58, 196, 64, "name");
        var rename = button(200, 58, 100, label("rename"), () -> {
            var value = name.getValue();
            if (!PanelProtocol.validName(value)) return;
            if (state.entries().get(slot).online()) order("rename", value);
            else host("rename", slot, value);
        });
        rename.active = false;
        name.setResponder(value -> rename.active = PanelProtocol.validName(value));
        if (!PanelActions.canOrder(state, state.entries().get(slot).name())) return;
        boolean empty = state.skins().isEmpty();
        button(0, 108, 300, empty ? label("default") : label("skin", state.skins().get(skin)), () -> {
            skin = (skin + 1) % state.skins().size();
            String draft = name.getValue();
            rebuildWidgets();
            name.setValue(draft);
        }).active = state.skins().size() > 1;
        button(0, 132, 148, label("apply"), () -> order("skin set", state.skins().get(skin))).active = !empty;
        button(152, 132, 148, label("reset"), () -> order("skin reset", ""));
    }

    private void work() {
        preview = button(0, 156, 148, label("preview"), () -> {
            pending = 40;
            preview.active = confirm.active = false;
            host("preview", 0, "");
        });
        confirm = button(152, 156, 148, label("confirm"), () -> {
            if (PanelActions.canConfirm(state(), displayedWork)) host("confirm", 0, displayedWork);
        });
        confirm.active = false;
        button(152, 180, 148, label("revoke"), () -> host("revoke", 0, ""));
    }

    private void show(Page next) {
        page = next;
        pending = 0;
        displayedWork = "";
        rebuildWidgets();
    }

    @Override public void onClose() {
        if (page != Page.HOME && state() != null) show(Page.HOME);
        else super.onClose();
    }

    private void order(String action, String value) {
        String selector = shown.entries().isEmpty() ? name.getValue() : shown.entries().get(slot).name();
        String text = PanelActions.command(state(), slot, selector, action, value);
        if (text != null) send(text);
    }

    private void send(String command) {
        if (state() == null) return;
        minecraft.gui.setScreen(null);
        if (state() != null) session.sendCommand(command);
    }

    @Override public void tick() {
        super.tick();
        var current = state();
        if (current == null) return;
        if (pending > 0 && (--pending == 0 || !current.work().equals(shown.work()))) pending = 0;
        if (shown.mode() != current.mode() || shown.entries().size() != current.entries().size()
                || !current.skins().equals(shown.skins())
                || !current.entries().isEmpty() && (!current.entries().get(slot).name().equals(shown.entries().get(slot).name())
                || current.entries().get(slot).online() != shown.entries().get(slot).online())) {
            show(Page.HOME);
        }
    }

    @Override void draw(GuiGraphicsExtractor g, PanelState state) {
        if (page == Page.WORK) {
            g.centeredText(font, label("work.info"), width / 2, top + 36, 0xff93e4b8);
            var description = font.split(pending > 0 ? label("pending") : PanelActions.workText(state.work()), 296);
            lines(g, description, 54, 9);
            displayedWork = state.work();
            preview.active = pending == 0;
            confirm.active = pending == 0 && description.size() <= 9 && PanelActions.canConfirm(state, displayedWork);
        } else if (slot < state.entries().size()) {
            var entry = state.entries().get(slot);
            boolean canOrder = PanelActions.canOrder(state, entry.name());
            if (page == Page.HOME) {
                var status = canOrder ? label(entry.online() ? "online" : "offline", entry.status())
                        : label(entry.online() ? "name.chat" : "name.repair");
                lines(g, font.split(status, 296), 58, 2);
            } else {
                lines(g, font.split(label("current", entry.name()), 296), 31, 2);
                if (canOrder) g.centeredText(font, label("skin.info"), width / 2, top + 90, 0xff93e4b8);
                lines(g, font.split(label("name.info"), 296), 165, 3);
            }
        } else if (name != null) {
            lines(g, font.split(label("first"), 296), 58, 2);
        }
    }
}
