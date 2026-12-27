package dev.minebot.client;

import java.util.List;
import net.minecraft.client.input.PreeditEvent;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SecretInputTest {
    @Test void shortcutsAndImePreeditCannotChangeOrRevealTheSelection() {
        var box = PanelActionsTest.secretField();
        box.insertText("canary");
        box.moveCursorToStart(true);
        for (int shortcut : new int[]{'c', 'x'}) {
            var event = TestKeys.shortcut(shortcut);
            assertTrue(shortcut == 'c' ? event.isCopy() : event.isCut());
            assertTrue(box.keyPressed(event));
            assertEquals("canary", box.secret());
            assertEquals("******", box.getHighlighted());
        }
        assertTrue(box.preeditUpdated(new PreeditEvent("ime", 0, List.of("ime"), 0)));
        assertEquals("******", box.getHighlighted());
        assertEquals("canary", box.secret());
    }
}
