package dev.minebot.client;

import dev.minebot.panel.PanelState;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PanelActionsTest {
    private static final PanelState.Entry BOT = new PanelState.Entry("小明", "Idle", true);
    private static final PanelState LOCAL = new PanelState(true, false, List.of(BOT), false, "Off", 10);
    private static final PanelState REMOTE = PanelState.remote(List.of(BOT));

    @Test void rejectsForgedHostAndMissingOrChangedSession() {
        Object first = new Object();
        assertFalse(PanelActions.allowed(first, first, null, true));
        assertFalse(PanelActions.allowed(first, first, LOCAL, false));
        assertFalse(PanelActions.allowed(first, first, REMOTE, true));
        assertFalse(PanelActions.allowed(first, new Object(), REMOTE, false));
        assertFalse(PanelActions.allowed(null, null, LOCAL, true));
        assertTrue(PanelActions.allowed(first, first, LOCAL, true));
        assertTrue(PanelActions.allowed(first, first, REMOTE, false));
    }

    @Test void emergencyNeverInterpolatesRemoteNamesAndCannotBeSentFromAHostSnapshot() {
        var entry = new PanelState.Entry("name {command}", "bad", true);
        assertEquals("minebot stop all", PanelActions.remoteStop(PanelState.remote(List.of(entry))));
        assertNull(PanelActions.remoteStop(LOCAL));
        assertNull(PanelActions.remoteStop(null));
        assertNull(PanelActions.remoteStop(PanelState.remote(List.of())));
        assertFalse(PanelActions.canStop(new PanelState(true, false, List.of(), false, "Off", 10)));
        assertTrue(PanelActions.canStop(new PanelState(true, false, List.of(), true, "Off", 10)));
    }

    @Test void modelReviewValidatesTargetAndBudgetBeforeEnabling() {
        String url = "https://example.invalid/v1/chat/completions";
        assertFalse(PanelActions.review("http://example.invalid", "demo", "test", "2"));
        assertFalse(PanelActions.review(url + "?token=abc", "demo", "test", "2"));
        assertFalse(PanelActions.review(url, "demo", "", "2"));
        assertFalse(PanelActions.review(url, "demo", "test", "0"));
        assertFalse(PanelActions.review(url, "demo", "test", "1001"));
        assertTrue(PanelActions.review(url, "demo", "test", "1000"));
        var saved = new dev.minebot.model.ModelClient.Settings(url, "first", 5, 3, "", java.util.UUID.randomUUID());
        assertTrue(PanelActions.review(url, "second", "", "5", saved));
        assertFalse(PanelActions.review(url + "/", "second", "", "5", saved));
        assertFalse(PanelActions.review(url, "invalid model", "", "5", saved));
        assertFalse(PanelActions.review(url, "second", "new-key", "5", saved));
    }

    @Test void setupShowsConnectionStateEvenWhenCommandStatusIncludesUsageAndInterval() {
        assertEquals(Component.translatable("minebot.model.off"),
                PanelActions.modelText("Off · Used 1 / 10 · Remaining 9 · Interval 10s"));
        assertEquals(Component.translatable("minebot.model.enabled", "9", Component.translatable("minebot.model.testing")),
                PanelActions.modelText("Enabled · 9 left · Testing · Used 1 / 10 · Remaining 9 · Interval 10s"));
    }

    @Test void changingTheEndpointDiscardsTheMaskedDraft() {
        var key = secretField();
        key.insertText("canary");
        key.endpointChanged("https://a.invalid", "https://a.invalid");
        assertEquals("******", key.getValue());
        key.endpointChanged("https://a.invalid", "https://b.invalid");
        assertTrue(key.secret().isEmpty());
        assertTrue(key.getValue().isEmpty());
    }

    @Test void pauseButtonAvoidsVisibleWidgetsEvenWhenDisabled() {
        var left = Button.builder(Component.literal("Left"), b -> {}).bounds(6, 6, 72, 20).build();
        var right = Button.builder(Component.literal("Right"), b -> {}).bounds(242, 6, 72, 20).build();
        left.active = false;
        assertEquals(new ScreenRectangle(6, 30, 72, 20), MineBotClient.pauseSlot(List.of(left, right), 320, 240));
        assertNull(MineBotClient.pauseSlot(List.of(left, right), 320, 26));
        ClientApi.setVisible(right, false);
        assertFalse(right.isActive());
        assertEquals(new ScreenRectangle(242, 6, 72, 20), MineBotClient.pauseSlot(List.of(left, right), 320, 240));
        ClientApi.setVisible(right, true);
        assertTrue(right.isActive());
    }

    static SecretField secretField() {
        Font font = new Font(null) {
            @Override public int width(String text) { return text.length(); }
            @Override public String plainSubstrByWidth(String text, int width) { return text; }
            @Override public String plainSubstrByWidth(String text, int width, boolean reverse) { return text; }
        };
        var box = new SecretField(font, 0, 0, 100, Component.literal("Key"));
        box.setResponder(text -> assertTrue(text.matches("[*]*")));
        return box;
    }

    @Test void onlyMasksReachTheEditBoxSelectionResponderAndNarration() {
        var box = secretField();
        box.insertText("canary");
        box.moveCursorToStart(true);
        assertEquals("******", box.getHighlighted());
        assertEquals("******", box.getValue());
        assertEquals("canary", box.secret());
        assertFalse(box.createNarrationMessage().getString().contains("canary"));
        box.insertText("next");
        box.deleteChars(-1);
        assertEquals("nex", box.secret());
        box.moveCursorToStart(true);
        box.insertText("invalid paste");
        assertEquals("", box.secret(), "A rejected replacement must not silently keep the old key");
        box.insertText("new");
        box.setValue("");
        assertEquals("", box.secret());
        assertEquals("", box.getValue());
    }
}
