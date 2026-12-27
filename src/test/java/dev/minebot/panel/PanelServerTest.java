package dev.minebot.panel;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PanelServerTest {
    @Test
    void onlyAnAuthorizedSubscriberGetsChangesAndOneClearOnRevocation() {
        var first = new PanelServer.Subscription();
        var second = new PanelServer.Subscription();
        var entry = new PanelState.Entry("MineBot", "idle", true);
        var state = new PanelState(false, false, List.of(entry), "", "", List.of());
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
