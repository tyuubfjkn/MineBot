package dev.minebot.client;

import dev.minebot.panel.PanelState;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.input.InputQuirks;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.PreeditEvent;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PanelActionsTest {
    private static final PanelState.Entry BOT = new PanelState.Entry("小明", "Idle", true);
    private static final PanelState LOCAL = new PanelState(true, false, List.of(BOT), "Off", "", List.of("Copper"));
    private static final PanelState REMOTE = new PanelState(false, false, List.of(BOT), "", "", List.of());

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

    @Test void emitsOnlyFixedCommandsForTheCurrentEntry() {
        assertNull(PanelActions.command(null, 0, "小明", "follow", ""));
        assertEquals("ai 小明 {follow}", PanelActions.command(REMOTE, 0, "小明", "follow", ""));
        assertEquals("ai 小明 {stop}", PanelActions.command(REMOTE, 0, "小明", "stop", ""));
        assertNull(PanelActions.command(REMOTE, 0, "小明", "rename", "Alex"));
        assertNull(PanelActions.command(REMOTE, 0, "Alex", "join", ""));
        assertNull(PanelActions.command(LOCAL, 0, "小明", "dig iron", ""));
        assertNull(PanelActions.command(LOCAL, 0, "小明", "rename", "all"));
        assertNull(PanelActions.command(LOCAL, 0, "小明", "rename", "A} {stop"));
        assertEquals("ai 小明 {rename 晨星}", PanelActions.command(LOCAL, 0, "小明", "rename", "晨星"));
        assertEquals("ai 小明 {skin set Copper}", PanelActions.command(LOCAL, 0, "小明", "skin set", "Copper"));
        assertNull(PanelActions.command(LOCAL, 0, "小明", "skin set", "Other"));
        var blank = new PanelState(true, false, List.of(), "Off", "", List.of());
        assertEquals("ai Atlas {join}", PanelActions.command(blank, 0, "Atlas", "join", ""));
        assertNull(PanelActions.command(blank, 0, "all", "join", ""));
        assertNull(PanelActions.command(blank, 0, "Atlas", "follow", ""));
    }

    @Test void confirmsOnlyTheDisplayedLocalPreview() {
        var preview = new PanelState(true, false, List.of(BOT), "Preview here", "", List.of());
        assertFalse(PanelActions.canConfirm(REMOTE, ""));
        assertFalse(PanelActions.canConfirm(LOCAL, "Off"));
        assertFalse(PanelActions.canConfirm(null, "Preview here"));
        assertFalse(PanelActions.canConfirm(preview, "Preview elsewhere"));
        assertTrue(PanelActions.canConfirm(preview, "Preview here"));
    }

    @Test void modelReviewValidatesTargetAndBudgetBeforeEnabling() {
        String url = "https://example.invalid/v1/chat/completions";
        assertFalse(PanelActions.review("http://example.invalid", "demo", "test", "2"));
        assertFalse(PanelActions.review(url + "?token=abc", "demo", "test", "2"));
        assertFalse(PanelActions.review(url, "demo", "", "2"));
        assertFalse(PanelActions.review(url, "demo", "test", "0"));
        assertFalse(PanelActions.review(url, "demo", "test", "1001"));
        assertTrue(PanelActions.review(url, "demo", "test", "1000"));
    }

    @Test void onlyMasksReachTheEditBoxSelectionResponderAndNarration() {
        Font font = new Font(null) {
            @Override public int width(String text) { return text.length(); }
            @Override public String plainSubstrByWidth(String text, int width) { return text; }
            @Override public String plainSubstrByWidth(String text, int width, boolean reverse) { return text; }
        };
        var box = new SecretField(font, 0, 0, 100, Component.literal("Key"));
        box.setResponder(text -> assertTrue(text.matches("[*]*")));
        box.insertText("canary");
        box.moveCursorToStart(true);
        assertEquals("******", box.getHighlighted());
        assertEquals("******", box.getValue());
        assertEquals("canary", box.secret());
        for (int shortcut : new int[]{'c', 'x'}) {
            assertTrue(box.keyPressed(new KeyEvent(0, shortcut, InputQuirks.EDIT_SHORTCUT_KEY_MODIFIER, false)));
            assertEquals("canary", box.secret());
        }
        assertFalse(box.createNarrationMessage().getString().contains("canary"));
        assertTrue(box.preeditUpdated(new PreeditEvent("ime", 0, List.of("ime"), 0)));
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
