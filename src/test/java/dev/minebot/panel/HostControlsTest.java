package dev.minebot.panel;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HostControlsTest {
    @Test void noPlayerCannotObtainAHostSnapshotOrMutateAnything() {
        assertNull(HostControls.snapshot(null));
        assertDoesNotThrow(() -> HostControls.enable(null, "", "", "", 0));
        assertDoesNotThrow(() -> HostControls.enable(null, "", "", "", 0, null));
    }

    @Test void offlineIsNotAnAlertButBlockedFrozenAndUnavailableAre() {
        var state = PanelState.remote(List.of(
                new PanelState.Entry("One", "Offline", false),
                new PanelState.Entry("Two", "Blocked", true, true),
                new PanelState.Entry("Three", "Frozen", false, true),
                new PanelState.Entry("Four", "Unavailable", false, true),
                new PanelState.Entry("Five", "Idle", true)));
        assertEquals(2, state.online());
        assertEquals(3, state.alerts());
        assertFalse(state.host());
        assertTrue(state.model().isEmpty());
        assertEquals(0, state.modelLimit());
    }
}
