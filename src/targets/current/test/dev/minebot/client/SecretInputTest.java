package dev.minebot.client;

import java.util.List;
import net.minecraft.client.input.InputQuirks;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.PreeditEvent;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SecretInputTest {
    @Test void shortcutsAndImePreeditCannotChangeOrRevealTheSelection() {
        var box = PanelActionsTest.secretField();
        box.insertText("canary");
        box.moveCursorToStart(true);
        for (int shortcut : new int[]{'c', 'x'}) {
            assertTrue(box.keyPressed(new KeyEvent(0, shortcut, InputQuirks.EDIT_SHORTCUT_KEY_MODIFIER, false)));
            assertEquals("canary", box.secret());
        }
        assertTrue(box.preeditUpdated(new PreeditEvent("ime", 0, List.of("ime"), 0)));
        assertEquals("******", box.getHighlighted());
        assertEquals("canary", box.secret());
    }
}
