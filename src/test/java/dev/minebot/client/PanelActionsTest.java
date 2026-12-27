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
        var preview = new PanelState(true, false, List.of(BOT),
                "Preview · 10 min after confirmation · #7 · here", "", List.of());
        assertFalse(PanelActions.canConfirm(REMOTE, ""));
        assertFalse(PanelActions.canConfirm(LOCAL, "Off"));
        assertFalse(PanelActions.canConfirm(null, "Preview here"));
        assertFalse(PanelActions.canConfirm(preview, "Preview · 10 min after confirmation · #7 · elsewhere"));
        assertFalse(PanelActions.canConfirm(preview, "Preview · 10 min after confirmation · #6 · here"));
        assertTrue(PanelActions.canConfirm(preview, "Preview · 10 min after confirmation · #7 · here"));
        var malformed = new PanelState(true, false, List.of(BOT), "Previewing", "", List.of());
        assertFalse(PanelActions.canConfirm(malformed, "Previewing"));
    }

    @Test void pendingJoinAndOfflineRepairCannotBeUsedToSendAnOrder() {
        var pending = new PanelState(true, false, List.of(), "Off", "Off", List.of(), PanelState.Mode.PREPARING);
        assertNull(PanelActions.command(pending, 0, "MineBot", "join", ""));
        var entry = new PanelState.Entry("MB-123456789abc4", "Unavailable", false);
        var repair = new PanelState(true, false, List.of(entry), "Off", "Off", List.of(), PanelState.Mode.RENAME_ONLY);
        assertNull(PanelActions.command(repair, 0, entry.name(), "join", ""));
        assertNull(PanelActions.command(repair, 0, entry.name(), "skin reset", ""));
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

    @Test void aDraftOrFailedReviewCannotChargeThePreviouslyEnabledService() {
        var active = new PanelState(true, false, List.of(BOT), "Off",
                "Enabled · 4 left · Configured, unverified", List.of());
        assertTrue(PanelActions.canTest(active, "", "", "", ""));
        String b = "https://b.invalid/v1";
        assertFalse(PanelActions.canTest(active, b, "", "", ""));
        assertFalse(PanelActions.canTest(active, "", "model-b", "", ""));
        assertFalse(PanelActions.canTest(active, "", "", "***", ""));
        assertFalse(PanelActions.canTest(active, "", "", "", "2"));
        assertFalse(PanelActions.review(b, "model-b", "abc", "0"));
        assertFalse(PanelActions.canTest(active, b, "model-b", "***", "0"));
        assertTrue(PanelActions.canDisable(active));
        assertTrue(PanelActions.review(b, "model-b", "abc", "2"));
        assertFalse(PanelActions.canTest(active, b, "model-b", "***", "2"));
        assertTrue(PanelActions.canTest(active, "", "", "", ""));
    }

    @Test void testRequiresActiveLocalServiceWithQuotaAtClickTime() {
        assertFalse(PanelActions.canTest(null, "", "", "", ""));
        assertFalse(PanelActions.canDisable(null));
        assertFalse(PanelActions.canDisable(REMOTE));
        assertTrue(PanelActions.canDisable(new PanelState(true, false, List.of(BOT), "Off", "Starting", List.of())));
        assertFalse(PanelActions.canTest(new PanelState(false, false, List.of(BOT), "",
                "Enabled · 1 left · Last request succeeded", List.of()), "", "", "", ""));
        for (String status : List.of("Off", "Starting", "Enabled", "Enabled · 0 left · Last request succeeded",
                "Enabled · 1 left · Testing")) {
            var current = new PanelState(true, false, List.of(BOT), "Off", status, List.of());
            assertFalse(PanelActions.canTest(current, "", "", "", ""), status);
        }
    }

    @Test void translatesStateWithoutChangingTheWorkScopeOrModelQuota() {
        String scope = "minecraft:overworld (-1, 62, 32) X -17..15 · 小明, Nova";
        assertEquals(Component.translatable("minebot.work.preview", "#7 · " + scope),
                PanelActions.workText("Preview · 10 min after confirmation · #7 · " + scope));
        assertEquals(Component.translatable("minebot.work.active", "593", scope),
                PanelActions.workText("Active · 593s left · " + scope));
        assertEquals(Component.translatable("minebot.model.enabled", "4", Component.translatable("minebot.model.testing")),
                PanelActions.modelText("Enabled · 4 left · Testing"));
        assertEquals(Component.translatable("minebot.model.off"), PanelActions.modelText("Off"));
        assertEquals(Component.translatable("minebot.work.off"), PanelActions.workText("Off"));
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
