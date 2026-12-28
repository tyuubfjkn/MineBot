package dev.minebot.command;

import dev.minebot.bot.BotRegistry;
import dev.minebot.bot.LocalRegistration;
import dev.minebot.bot.ProfileStore;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import net.minecraft.SharedConstants;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LocalOrderTest {
    private final UUID owner = UUID.randomUUID();
    private static final String TAIL = "MineBot {join}";

    @Test void onlyTheExactOperationFirstOrderCanBeConsumedOnce() {
        String command = "minebot follow stop";
        LocalOrder.fromPacket(owner, command, () -> {
            assertFalse(LocalOrder.consume(owner, "minebot stop all"));
            assertFalse(LocalOrder.consume(UUID.randomUUID(), command));
            assertTrue(LocalOrder.consume(owner, command));
            assertFalse(LocalOrder.consume(owner, command));
        });
        LocalOrder.fromPacket(owner, "execute run " + command, () ->
                assertFalse(LocalOrder.consume(owner, command)));
    }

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

    @Test void nestedNonAiPacketCannotConsumeAnOuterDirectOrder() {
        LocalOrder.fromPacket(owner, "ai " + TAIL, () -> {
            LocalOrder.fromPacket(owner, "function demo:test", () -> assertFalse(LocalOrder.consume(owner, TAIL)));
            assertTrue(LocalOrder.consume(owner, TAIL));
        });
    }

    @Test void survivalOrdersReachTheSameParserAsDedicatedOrders(@TempDir Path world) throws Exception {
        SharedConstants.tryDetectVersion();
        var file = LocalRegistration.open(world, owner, "MineBot");
        try (var profiles = ProfileStore.open(world)) {
            var registry = BotRegistry.load(file, world.getFileName().toString(), profiles,
                    (binding, name) -> BotRegistry.Verdict.VERIFIED);
            for (String word : List.of("join", "follow", "wait", "stop", "status", "leave", "retreat",
                    "return", "skin reset", "skin set Alex", "bridge 2", "mine iron 1", "deliver",
                    "confirm", "resume", "Please follow me.")) {
                var tail = "MineBot {" + word + "}";
                LocalOrder.fromPacket(owner, "ai " + tail, () -> {
                    assertTrue(LocalOrder.consume(owner, tail));
                    String receipt = AiCommand.route(registry, owner, tail, (id, action) -> "accepted",
                            (ids, step) -> "accepted", (ids, input) -> "accepted", (id, skin) -> "accepted");
                    assertTrue(receipt.contains("accepted"));
                });
            }
        }
    }
}
