package dev.minebot.panel;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PanelServerTest {
    @Test void noSetupWithoutAnAuthorizedIntegratedPlayer() {
        assertThrows(IllegalArgumentException.class, () -> PanelServer.openSetup(null));
        assertNull(PanelServer.takeSetup(null));
        assertFalse(PanelServer.currentSetup(null, null));
    }

    @Test
    void onlyAnAuthorizedSubscriberGetsChangesAndOneClearOnRevocation() {
        var first = new PanelServer.Subscription();
        var second = new PanelServer.Subscription();
        var entry = new PanelState.Entry("MineBot", "idle", true);
        var state = PanelState.remote(List.of(entry));
        assertNull(first.change(null));
        assertEquals(state, first.change(state).state());
        assertNull(first.change(state));
        assertNull(second.change(null));
        assertEquals(state, second.change(state).state());
        assertNull(first.change(null).state());
        assertNull(first.change(null));
        assertNull(second.change(state));
        assertEquals(state, first.change(state).state());
    }
}
