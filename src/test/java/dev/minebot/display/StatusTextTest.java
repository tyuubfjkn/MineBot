package dev.minebot.display;

import dev.minebot.survival.Vitals;
import dev.minebot.task.Outcome;
import dev.minebot.task.Outcome.State;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StatusTextTest {
    private static final Vitals NORMAL = new Vitals(18.5F, 24, 14);
    private static final Outcome MINING = new Outcome(State.RUNNING, "mine_iron", 2);

    @Test void twoLinesWithRealMaximumAndConfirmedProgress() {
        var text = StatusText.render(NORMAL, MINING, 3, "NONE");
        assertEquals("HP 18.5/24 · Food 14/20", text.vitals());
        assertEquals("Mining iron 2/3", text.activity());
        assertEquals("Bridge 1/5", StatusText.render(NORMAL, new Outcome(State.RUNNING, "bridge", 1),
                5, "NONE").activity());
    }

    @Test void dangerBeatsProgressAndLowHealth() {
        var low = new Vitals(6, 20, 4);
        var warning = StatusText.render(low, MINING, 3, "PLAYER_DANGER");
        assertEquals("Player danger", warning.activity());
        assertTrue(warning.urgent());
        assertTrue(StatusText.render(NORMAL, MINING, 3, "SELF_DANGER").urgent());
        assertEquals("Low HP", StatusText.render(low, MINING, 3, "NONE").activity());
        assertFalse(StatusText.render(NORMAL, MINING, 3, "NONE").urgent());
    }

    @Test void neverEchoUnknownActionsOrPrivateReasons() {
        String secret = "by Captain\n/ai Scout {follow} at -40 19 30";
        for (var state : State.values()) {
            var text = StatusText.render(NORMAL, new Outcome(state, secret, 0), 0, secret);
            assertFalse(text.activity().contains("Captain"));
            assertEquals(1, text.activity().lines().count());
            if (state == State.CANCELLED) assertEquals("Stopped", text.activity());
        }
    }
}
