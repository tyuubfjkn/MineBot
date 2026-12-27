package dev.minebot.command;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LocalOrderTest {
    private final UUID owner = UUID.randomUUID();
    private static final String TAIL = "MineBot {join}";

    @Test void onlyOneExactPlayerPacketCanStartTheOrder() {
        assertFalse(LocalOrder.consume(owner, TAIL));
        LocalOrder.fromPacket(owner, "ai " + TAIL, () -> {
            assertFalse(LocalOrder.consume(UUID.randomUUID(), TAIL));
            assertFalse(LocalOrder.consume(owner, "MineBot {leave}"));
            assertTrue(LocalOrder.consume(owner, TAIL));
            assertFalse(LocalOrder.consume(owner, TAIL));
        });
        assertFalse(LocalOrder.consume(owner, TAIL));
    }

    @Test void commandsInvokedByOtherCommandsReceiveNoPermission() {
        for (String text : List.of("function demo:test", "execute as @s run ai " + TAIL,
                "say ai " + TAIL, "ai MineBot {follow}")) {
            LocalOrder.fromPacket(owner, text, () -> assertFalse(LocalOrder.consume(owner, TAIL)));
        }
        assertThrows(IllegalArgumentException.class, () ->
                LocalOrder.fromPacket(owner, "ai " + TAIL, () -> { throw new IllegalArgumentException(); }));
        assertFalse(LocalOrder.consume(owner, TAIL));
    }

    @Test void previewHasNoSkinWritesWorkOrPaidModelRoute() {
        for (String word : List.of("join", "follow", "wait", "stop", "status", "leave", "retreat",
                "return", "resetname", "rename Atlas", "rename 星辰"))
            assertTrue(LocalOrder.enabled(word), word);
        for (String word : List.of("skin reset", "skin set Alex", "bridge 2", "mine iron 1", "deliver",
                "confirm", "resume", "Please follow me.", "rename Test please", "join now"))
            assertFalse(LocalOrder.enabled(word), word);
    }
}
