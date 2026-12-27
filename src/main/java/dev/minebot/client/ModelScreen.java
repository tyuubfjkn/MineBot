package dev.minebot.client;

import dev.minebot.panel.HostControls;
import dev.minebot.panel.PanelState;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

final class ModelScreen extends PanelPage {
    private static final int PAGE_SIZE = 10;
    private EditBox endpoint, model, limit;
    private SecretField key;
    private String lastEndpoint = "";
    private boolean invalid;
    private int page;
    private final List<FormattedCharSequence> review = new ArrayList<>();
    private Button test, disable;

    ModelScreen(ClientPacketListener session, MineBotScreen parent) {
        super(session, parent, "model");
    }

    @Override void populate(PanelState state) {
        clearInputs();
        if (!state.host()) return;
        endpoint = input(94, 72, 206, 2049, "model.endpoint");
        model = input(94, 96, 206, 257, "model.name");
        key = addRenderableWidget(new SecretField(font, left + 94, top + 120, 206, label("model.key")));
        limit = input(94, 144, 206, 5, "model.limit");
        test = button(0, 180, 94, label("model.test"), () -> {
            if (canTest(state())) host("test", 0, "");
        });
        disable = button(98, 180, 50, label("model.disable"), () -> host("disable", 0, ""));
        button(152, 180, 148, label("model.review"), this::reviewTarget);
        button(0, 206, 300, label("back"), this::onClose);
        endpoint.setResponder(value -> {
            if (!lastEndpoint.equals(value)) {
                lastEndpoint = value;
                key.setValue("");
            }
            edited();
        });
        for (var field : List.of(model, key, limit)) field.setResponder(value -> edited());
        updateButtons(state);
    }

    private void edited() {
        invalid = false;
        updateButtons(state());
    }

    private boolean canTest(PanelState state) {
        return PanelActions.canTest(state, endpoint.getValue(), model.getValue(), key.getValue(), limit.getValue());
    }

    private void updateButtons(PanelState state) {
        test.active = canTest(state);
        disable.active = PanelActions.canDisable(state);
    }

    private boolean valid() {
        return PanelActions.review(endpoint.getValue(), model.getValue(), key.secret(), limit.getValue());
    }

    private void reviewTarget() {
        invalid = !valid();
        if (invalid) return;
        review.addAll(font.split(Component.literal(endpoint.getValue()), 296));
        review.addAll(font.split(label("model.target", model.getValue(), limit.getValue()), 296));
        showPage(0);
    }

    private void showPage(int index) {
        page = index;
        clearFocus();
        clearWidgets();
        // A double-click on Review or Next must never enable the connection.
        button(0, 180, 148, label("model.enable"), this::enable).active = (page + 1) * PAGE_SIZE >= review.size();
        if ((page + 1) * PAGE_SIZE < review.size()) {
            button(152, 180, 148, label("next"), () -> showPage(page + 1));
        }
        button(0, 206, 148, label("previous"), () -> showPage(page - 1)).active = page > 0;
        button(152, 206, 148, label("back"), this::onClose);
    }

    private void enable() {
        var current = state();
        if (current == null || !current.host() || review.isEmpty() || !valid()) return;
        String target = endpoint.getValue(), id = model.getValue(), secret = key.secret();
        int max = Integer.parseInt(limit.getValue());
        if (PanelConnection.onHost(session, player -> HostControls.enable(player, target, id, secret, max))) {
            minecraft.gui.setScreen(null);
        }
    }

    @Override public void onClose() {
        if (!review.isEmpty() && state() != null) rebuildWidgets();
        else super.onClose();
    }

    private void clearInputs() {
        review.clear();
        invalid = false;
        if (key == null) return;
        key.setValue("");
        endpoint.setValue("");
        model.setValue("");
        limit.setValue("");
        lastEndpoint = "";
    }

    @Override public void removed() {
        clearInputs();
        super.removed();
    }

    @Override void draw(GuiGraphicsExtractor g, PanelState state) {
        if (!state.host()) return;
        lines(g, font.split(label("model.warning"), 296), 28, 2);
        if (review.isEmpty()) {
            updateButtons(state);
            lines(g, font.split(invalid ? label("model.invalid") : PanelActions.modelText(state.model()), 296), 50, 2);
            String[] labels = {"model.endpoint", "model.name", "model.key", "model.limit"};
            for (int i = 0; i < labels.length; i++) {
                g.text(font, label(labels[i]), left, top + 78 + 24 * i, 0xffffffff);
            }
        } else {
            g.centeredText(font, label("model.check", page + 1, (review.size() + PAGE_SIZE - 1) / PAGE_SIZE),
                    width / 2, top + 54, 0xff93e4b8);
            lines(g, review.subList(page * PAGE_SIZE, review.size()), 68, PAGE_SIZE);
        }
    }
}
