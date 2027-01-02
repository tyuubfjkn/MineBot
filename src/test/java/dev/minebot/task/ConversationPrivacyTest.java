package dev.minebot.task;

import dev.minebot.bot.BotId;
import dev.minebot.bot.ContextStore;
import dev.minebot.model.WorkLimits;
import dev.minebot.model.WorldSummary;
import dev.minebot.model.WorldSummary.Exchange;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ConversationPrivacyTest {
    @Test void labelledCoordinatePairsNeverReachHistoryTopicsTransfersOrDisk(@TempDir Path world) throws IOException {
        var key = new ContextStore.Key("a".repeat(64), UUID.randomUUID(), Set.of(new BotId(UUID.randomUUID())));
        var next = new ContextStore.Key("b".repeat(64), key.owner(), key.targets());
        var locations = List.of("基地坐标 123, -456", "坐標：120，64", "coordinates: 75 -260",
                "base coords (85, -136)", "村庄坐标是 155, 92", "coords are [−45, +221]");
        for (String count : List.of("两人一共挖 3 块，我拿 2 块", "用 6 块石头搭桥，留 12 块",
                "I want 2 blocks and 6 torches.", "Use 2, 3 is too many"))
            assertEquals(count, Exchange.context(count));
        try (var store = ContextStore.open(world, true)) {
            var log = new ConversationLog(store);
            for (String location : locations) {
                assertEquals("[redacted]", Exchange.context(location), location);
                assertFalse(ContextStore.validNote("preference: " + location), location);
                log.add(key, new Exchange("记住" + location, "好"), 65536);
                log.add(key, new Exchange("基地在哪", location), 65536);
            }
            log.add(key, new Exchange("记住优先带火把", "收到"), 65536);
            var recent = log.view(key, 65536);
            log.compact(key, 65536);
            var compacted = log.view(key, 65536);
            log.providerChanged(key.endpoint(), next.endpoint());
            assertEquals(1, log.requestTransfer(next));
            log.confirmTransfer(next);
            assertEquals(List.of("preference: 优先带火把"), store.get(next).notes());
            for (var view : List.of(recent, compacted, log.view(next, 65536))) {
                String replay = replay(view);
                assertTrue(replay.contains("优先带火把"));
                for (String location : locations) assertFalse(replay.contains(location), replay);
            }
        }
        String disk = Files.readString(world.resolve("minebot-context-local.json"));
        for (String location : locations) assertFalse(disk.contains(location), disk);
    }

    @Test void lowercaseHandlesNeverReachReplayTopicsOrDisk(@TempDir Path world) throws IOException {
        var key = new ContextStore.Key("a".repeat(64), UUID.randomUUID(), Set.of(new BotId(UUID.randomUUID())));
        ConversationLog.View recent, compacted;
        try (var store = ContextStore.open(world, true)) {
            var log = new ConversationLog(store);
            log.add(key, new Exchange("remember player alice is my teammate", "OK"), 65536);
            log.add(key, new Exchange("Please remember that user cedar helped me", "OK"), 65536);
            log.add(key, new Exchange("Who built the bridge?", "owner willow built your bridge"), 65536);
            log.add(key, new Exchange("Remember Player safety first", "OK"), 65536);
            recent = log.view(key, 65536);
            log.compact(key, 65536);
            compacted = log.view(key, 65536);
        }
        assertTrue(recent.history().size() > compacted.history().size());
        assertTrue(compacted.notes().stream().anyMatch(note -> note.contains("Who built the bridge?")));
        var disk = Files.readString(world.resolve("minebot-context-local.json"));
        try (var store = ContextStore.open(world, true)) {
            assertTrue(store.healthy());
            var reopened = new ConversationLog(store).view(key, 65536);
            assertAll(() -> assertPrivate(replay(recent)), () -> assertPrivate(compacted.notes().toString()),
                    () -> assertPrivate(replay(compacted)), () -> assertPrivate(disk), () -> assertPrivate(replay(reopened)));
        }
    }

    private static String replay(ConversationLog.View view) {
        var actor = new WorldSummary.Actor(18, 20, true, 12, 5, true, 0, 0, List.of());
        var role = new WorldSummary.Role(actor, "", "idle", 0, 0, 0, 0, 0);
        return new WorldSummary("What do you remember?", List.of(), "", Map.of("b1", role), List.of(), List.of(),
                WorkLimits.NONE, view.history(), "", view.notes(), view.limit()).json();
    }

    private static void assertPrivate(String text) {
        assertTrue(text.contains("Player safety first"), text);
        assertFalse(text.contains("alice") || text.contains("cedar") || text.contains("willow"), text);
    }
}
