package dev.minebot.panel;

import dev.minebot.bot.BotId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HostControlsTest {
    @Test void noPlayerCannotObtainAHostSnapshotOrMutateAnything() {
        assertNull(HostControls.snapshot(null));
        HostControls.act(null, "add", 0, "");
        HostControls.enable(null, "", "", "", 0);
    }

    @Test void staleOrNonPreviewTextCannotConfirmAnotherArea() {
        var shown = "Preview · MineBot";
        assertTrue(HostControls.samePreview(shown, shown));
        assertFalse(HostControls.samePreview(shown, "Preview · MineBot, Nova"));
        assertFalse(HostControls.samePreview("Off", "Off"));
        assertFalse(HostControls.samePreview("Active", "Active"));
        assertFalse(HostControls.samePreview(null, shown));
    }

    @Test void stableSlotsOnlyAllowStopToTargetBoth() {
        var first = new BotId(UUID.randomUUID());
        var second = new BotId(UUID.randomUUID());
        var registered = List.of(first, second);
        assertEquals(List.of(second), HostControls.targets(registered, 1, false));
        assertEquals(List.of(first), HostControls.targets(registered, 0, true));
        assertEquals(registered, HostControls.targets(registered, -1, true));
        assertThrows(IllegalArgumentException.class, () -> HostControls.targets(registered, -1, false));
        assertThrows(IllegalArgumentException.class, () -> HostControls.targets(registered, -2, true));
        assertThrows(IllegalArgumentException.class, () -> HostControls.targets(List.of(first), 1, true));
    }
}
