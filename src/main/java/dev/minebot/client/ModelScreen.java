package dev.minebot.client;

import dev.minebot.model.ModelClient;
import dev.minebot.panel.HostControls;
import dev.minebot.panel.PanelServer;
import dev.minebot.panel.PanelState;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

final class ModelScreen extends PanelPage {
    private static final int PAGE_SIZE = 10;
    private EditBox endpoint, model, limit;
    private SecretField key;
    private Button previousModel;
    private String lastEndpoint;
    private ModelClient.Settings reuse;
    private boolean invalid;
    private int page;
    private final List<FormattedCharSequence> review = new ArrayList<>();
    private final PanelServer.Setup request;

    ModelScreen(ClientPacketListener session, PanelServer.Setup request) {
        super(session, null, "model");
        this.request = request;
        if (request.settings.revision() != null) reuse = request.settings;
    }

    @Override boolean currentSession() {
        return PanelServer.currentSetup(minecraft.getSingleplayerServer(), request);
    }

    @Override void populate(PanelState state) {
        var saved = request.settings;
        String address = endpoint == null ? saved.endpoint() : endpoint.getValue();
        String name = model == null ? saved.model() : model.getValue();
        String count = limit == null ? Integer.toString(saved.limit()) : limit.getValue();
        clearInputs();
        if (!state.host()) return;
        endpoint = input(94, 72, 206, 2049, "model.endpoint");
        model = input(94, 96, 206, 257, "model.name");
        key = addRenderableWidget(new SecretField(font, left + 94, top + 120, 206, label("model.key")));
        limit = input(94, 144, 206, 5, "model.limit");
        endpoint.setValue(address);
        lastEndpoint = address;
        model.setValue(name);
        limit.setValue(count);
        if (reuse != null) key.setHint(label("model.reuse"));
        if (!saved.previous().isEmpty()) {
            previousModel = button(0, 180, 148, label("model.previous"), () -> model.setValue(saved.previous()));
            previousModel.active = reuse != null;
        }
        button(152, 180, 148, label("model.review"), this::reviewTarget);
        button(0, 206, 300, label("back"), this::onClose);
        endpoint.setResponder(value -> {
            if (!lastEndpoint.equals(value)) forgetReuse();
            key.endpointChanged(lastEndpoint, value);
            lastEndpoint = value;
            edited();
        });
        key.setResponder(value -> {
            forgetReuse();
            edited();
        });
        for (var field : List.of(model, limit)) field.setResponder(value -> edited());
    }

    private void forgetReuse() {
        reuse = null;
        if (previousModel != null) previousModel.active = false;
        key.setHint(label("model.key"));
    }

    private void edited() { invalid = false; }

    private boolean valid() {
        return PanelActions.review(endpoint.getValue(), model.getValue(), key.secret(), limit.getValue(), reuse);
    }

    private void reviewTarget() {
        invalid = !valid();
        if (invalid) return;
        review.addAll(font.split(Component.literal(endpoint.getValue()), 296));
        if (!request.settings.endpoint().isEmpty() && !request.settings.endpoint().equals(endpoint.getValue()))
            review.addAll(font.split(label("model.changed"), 296));
        review.addAll(font.split(label("model.target", model.getValue(), limit.getValue()), 296));
        int used = request.settings.used();
        review.addAll(font.split(label("model.usage", used, limit.getValue(),
                Math.max(0, Integer.parseInt(limit.getValue()) - used)), 296));
        review.addAll(font.split(label(reuse == null ? "model.newKey" : "model.reuse"), 296));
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
        var accepted = reuse;
        if (PanelConnection.onHost(session, request, player -> HostControls.enable(player, target, id, secret, max, accepted))) {
            ClientApi.setScreen(minecraft, null);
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
        key.setResponder(value -> {});
        key.setValue("");
    }

    @Override public void removed() {
        clearInputs();
        super.removed();
    }

    @Override void draw(Canvas g, PanelState state) {
        if (!state.host()) return;
        lines(g, font.split(label("model.warning"), 296), 28, 2);
        if (review.isEmpty()) {
            lines(g, font.split(invalid ? label("model.invalid") : PanelActions.modelText(state.model()), 296), 50, 2);
            String[] labels = {"model.endpoint", "model.name", "model.key", "model.limit"};
            for (int i = 0; i < labels.length; i++) {
                g.text(label(labels[i]), left, top + 78 + 24 * i, 0xffffffff);
            }
        } else {
            g.centeredText(label("model.check", page + 1, (review.size() + PAGE_SIZE - 1) / PAGE_SIZE),
                    width / 2, top + 54, 0xff93e4b8);
            lines(g, review.subList(page * PAGE_SIZE, review.size()), 68, PAGE_SIZE);
        }
    }
}
