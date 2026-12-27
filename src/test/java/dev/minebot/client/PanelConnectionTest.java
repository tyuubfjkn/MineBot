package dev.minebot.client;

import dev.minebot.panel.PanelProtocol.Update;
import dev.minebot.panel.PanelState;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PanelConnectionTest {
    @Test
    void withdrawalClearsTheViewAndLatePacketsCannotReviveADetachedReceiver() {
        var packet = new Update(List.of(new PanelState.Entry("Nova", "idle", true)));
        var receiver = new PanelConnection.Remote();
        assertNull(receiver.state());
        receiver.receive(packet);
        assertEquals(packet.state(), receiver.state());
        receiver.receive(new Update(List.of()));
        assertNull(receiver.state());
        receiver.receive(packet);
        assertNotNull(receiver.state());
        receiver.close();
        assertNull(receiver.state());
        receiver.receive(packet);
        assertNull(receiver.state());
    }
}
