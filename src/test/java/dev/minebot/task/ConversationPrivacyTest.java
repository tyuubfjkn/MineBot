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
