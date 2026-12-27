package dev.minebot.client;

import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.InputQuirks;
import net.minecraft.client.input.KeyEvent;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SecretInputTest {
    @Test void legacyShortcutsAndCommittedCharactersNeverExposeTheKey() {
        var box = PanelActionsTest.secretField();
        box.setFocused(true);
        box.insertText("canary");
        box.moveCursorToStart(true);
        for (int shortcut : new int[]{'C', 'X'}) {
            assertTrue(box.keyPressed(new KeyEvent(shortcut, 0, InputQuirks.EDIT_SHORTCUT_KEY_MODIFIER)));
            assertEquals("canary", box.secret());
            assertEquals("******", box.getHighlighted());
        }
        // 1.21.11 only sends committed characters, including input from an IME.
        assertTrue(box.charTyped(new CharacterEvent('a', 0)));
        assertEquals("a", box.secret());
        assertEquals("*", box.getValue());
        assertTrue(box.charTyped(new CharacterEvent('密', 0)));
        assertEquals("", box.secret());
        assertEquals("", box.getValue());
    }
}
