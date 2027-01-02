package dev.minebot.preview;

import static dev.minebot.preview.CommandProbe.check;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** Opt-in widget checks inside CommandProbe's marked, empty, integrated game directory. */
final class SetupProbe {
    private static final String URL = "https://127.0.0.1/v1/chat/completions";
    private static final String FIRST = "probe-first", SECOND = "probe-second";

    private SetupProbe() {}

    static boolean isForm(Screen screen) {
        return screen != null && screen.getClass().getName().equals("dev.minebot.client.ModelScreen");
    }

    private record Fields(EditBox endpoint, EditBox model, EditBox key, EditBox limit) {}

    private static Fields fields(Screen screen, String endpoint, String model, String limit) {
        var inputs = screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).toList();
        check(inputs.size() == 4, "expected four setup inputs");
        var f = new Fields(inputs.get(0), inputs.get(1), inputs.get(2), inputs.get(3));
        check(f.endpoint.getValue().equals(endpoint), "unexpected endpoint");
        check(f.model.getValue().equals(model), "unexpected model");
        check(f.key.getValue().isEmpty(), "key must never be prefilled");
        check(f.limit.getValue().equals(limit), "unexpected request limit");
        return f;
    }

    private static void press(Screen screen, String key) {
        String caption = Component.translatable("minebot." + key).getString();
        var button = screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> b.active && ProbeWidget.visible(b) && b.getMessage().getString().equals(caption))
                .findFirst();
        check(button.isPresent(), "missing active button " + key);
        ProbeWidget.press(button.orElseThrow());
    }

    static void first(Screen screen, String canary) {
        var f = fields(screen, "", "", "100");
        f.endpoint.setValue(URL);
        f.model.setValue(FIRST);
        f.limit.setValue("5");
        press(screen, "model.review");
        f = fields(screen, URL, FIRST, "5");
        f.key.insertText(canary);
        check(f.key.getValue().equals("*".repeat(canary.length())), "key not masked");
        press(screen, "model.review");
        press(screen, "back");
        f = fields(screen, URL, FIRST, "5");
        f.key.insertText(canary);
        press(screen, "model.review");
        press(screen, "model.enable");
        check(f.key.getValue().isEmpty(), "key retained after closing");
    }

    static void cancel(Screen screen, String canary) {
        var f = fields(screen, URL, FIRST, "5");
        f.model.setValue("cancelled");
        f.limit.setValue("9");
        f.endpoint.setValue(URL + "/different");
        press(screen, "model.review");
        f = fields(screen, URL + "/different", "cancelled", "9");
        f.key.insertText(canary);
        f.endpoint.setValue(URL);
        press(screen, "model.review");
        fields(screen, URL, "cancelled", "9");
        press(screen, "back");
    }

    static void change(Screen screen) {
        var f = fields(screen, URL, FIRST, "5");
        f.model.setValue("invalid model");
        press(screen, "model.review");
        fields(screen, URL, "invalid model", "5").model.setValue(SECOND);
        press(screen, "model.review");
        press(screen, "back");
        fields(screen, URL, SECOND, "5");
        press(screen, "model.review");
        press(screen, "model.enable");
    }

    /** Simulate an invalid submission past form validation. It fails before HTTP initialization. */
    static void reject(ServerPlayer host) {
        try {
            Class.forName("dev.minebot.panel.HostControls")
                    .getMethod("enable", ServerPlayer.class, String.class, String.class, String.class, int.class)
                    .invoke(null, host, URL, "invalid model", "invalid key", 8);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("setup rejection fixture unavailable");
        }
    }

    static void restore(Screen screen) {
        fields(screen, URL, SECOND, "5");
        press(screen, "model.previous");
        fields(screen, URL, FIRST, "5");
        press(screen, "model.review");
        press(screen, "model.enable");
    }

    static void verifyRestored(Screen screen) {
        fields(screen, URL, FIRST, "5");
        press(screen, "back");
    }

    static void verifyOff(Screen screen) {
        var f = fields(screen, "", "", "5");
        f.endpoint.setValue(URL);
        f.model.setValue(FIRST);
        press(screen, "model.review");
        fields(screen, URL, FIRST, "5");
        press(screen, "back");
    }
}
