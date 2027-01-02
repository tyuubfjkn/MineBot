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
    private static final String TAIL = "bot join MineBot";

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

    @Test void groupedAndPaidPacketsCannotBeNormalizedOrReplayed() {
        for (String raw : List.of("minebot command follow stop", "minebot talk stop A  B")) {
            LocalOrder.fromPacket(owner, raw, () -> {
                assertFalse(LocalOrder.consume(owner, raw.replace("command ", "").replace("  ", " ")));
                assertTrue(LocalOrder.consume(owner, raw));
                assertFalse(LocalOrder.consume(owner, raw));
            });
            assertFalse(LocalOrder.consume(owner, raw));
        }
    }

    @Test void onlyOneExactPlayerPacketCanStartTheOrder() {
        assertFalse(LocalOrder.consume(owner, "minebot " + TAIL));
        LocalOrder.fromPacket(owner, "minebot " + TAIL, () -> {
            assertFalse(LocalOrder.consume(UUID.randomUUID(), "minebot " + TAIL));
            assertFalse(LocalOrder.consume(owner, "minebot bot leave MineBot"));
            assertTrue(LocalOrder.consume(owner, "minebot " + TAIL));
            assertFalse(LocalOrder.consume(owner, "minebot " + TAIL));
        });
        assertFalse(LocalOrder.consume(owner, "minebot " + TAIL));
    }

    @Test void commandsInvokedByOtherCommandsReceiveNoPermission() {
        for (String text : List.of("function demo:test", "execute as @s run minebot " + TAIL,
                "say minebot " + TAIL, "minebot command follow MineBot")) {
            LocalOrder.fromPacket(owner, text, () -> assertFalse(LocalOrder.consume(owner, "minebot " + TAIL)));
        }
        assertThrows(IllegalArgumentException.class, () ->
                LocalOrder.fromPacket(owner, "minebot " + TAIL, () -> { throw new IllegalArgumentException(); }));
        assertFalse(LocalOrder.consume(owner, "minebot " + TAIL));
    }

    @Test void nestedOtherPacketCannotConsumeAnOuterDirectOrder() {
        LocalOrder.fromPacket(owner, "minebot " + TAIL, () -> {
            LocalOrder.fromPacket(owner, "function demo:test", () -> assertFalse(LocalOrder.consume(owner, "minebot " + TAIL)));
            assertTrue(LocalOrder.consume(owner, "minebot " + TAIL));
        });
    }

    @Test void survivalOrdersReachTheSameParserAsDedicatedOrders(@TempDir Path world) throws Exception {
        SharedConstants.tryDetectVersion();
        var file = LocalRegistration.open(world, owner, "MineBot");
        try (var profiles = ProfileStore.open(world)) {
            var registry = BotRegistry.load(file, world.getFileName().toString(), profiles,
                    (binding, name) -> BotRegistry.Verdict.VERIFIED);
            for (String tail : List.of("bot join MineBot", "command follow MineBot", "wait MineBot",
                    "stop MineBot", "status MineBot", "leave MineBot", "retreat MineBot", "return MineBot",
                    "bot skin reset MineBot", "bot skin set MineBot Alex", "bridge MineBot 2",
                    "mine MineBot iron 1", "deliver MineBot", "confirm MineBot", "resume MineBot")) {
                LocalOrder.fromPacket(owner, "minebot " + tail, () -> {
                    assertTrue(LocalOrder.consume(owner, "minebot " + tail));
                    String receipt = FixedRoute.route(registry, owner, tail, (id, action) -> "accepted",
                            (ids, step) -> "accepted", (id, skin) -> "accepted");
                    assertTrue(receipt.contains("accepted"));
                });
            }
        }
    }
}
