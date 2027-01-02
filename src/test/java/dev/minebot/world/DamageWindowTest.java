package dev.minebot.world;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DamageWindowTest {
    @Test void repeatedHitsDoNotPostponeTheNextUpdate() {
        var window = new DamageWindow();
        assertTrue(window.report("arrow", 7, false));
        assertFalse(window.report("arrow", 66, false));
        assertTrue(window.report("arrow", 67, false));
    }

    @Test void distinctCausesAndLowHealthEscalateImmediately() {
        var window = new DamageWindow();
        assertTrue(window.report("arrow", 100, false));
        assertTrue(window.report("fall", 101, false));
        assertFalse(window.report("arrow", 112, false));
        assertTrue(window.report("arrow", 113, true));
        assertFalse(window.report("arrow", 114, true));
        assertFalse(window.report("arrow", 160, true));
        assertTrue(window.report("arrow", 173, true));
    }

    @Test void recoveryRearmsLowHealthWithoutResettingOrdinaryHits() {
        var window = new DamageWindow();
        assertTrue(window.report("arrow", 1, true));
        assertFalse(window.report("arrow", 10, false));
        assertTrue(window.report("arrow", 15, true));
        assertFalse(window.report("arrow", 16, true));
    }
}
