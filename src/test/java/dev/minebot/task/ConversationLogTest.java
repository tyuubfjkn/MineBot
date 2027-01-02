package dev.minebot.task;

import dev.minebot.bot.BotId;
import dev.minebot.bot.ContextStore;
import dev.minebot.bot.ContextStore.Key;
import dev.minebot.model.ModelClient;
import dev.minebot.model.WorldSummary.Exchange;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ConversationLogTest {
    private final UUID owner = UUID.randomUUID();
    private final BotId id = new BotId(UUID.randomUUID());
    private final Key key = new Key("c".repeat(64), owner, Set.of(id));
    private final ContextStore store = ContextStore.memory();
    private final ConversationLog log = new ConversationLog(store);

    @Test void transferWarnsAboutUnshownVerbatimPreferencesWithoutRevealingThem() {
        var next = new Key("d".repeat(64), owner, Set.of(id));
        var materials = List.of("石砖", "白桦木", "火把", "玻璃", "羊毛", "黑曜石");
        try (var provider = ModelClient.disabled()) {
            for (String material : materials)
                log.add(key, new Exchange("记住我喜欢" + material, "收到"), 65536);
            assertFalse(log.manage(key, "show", "", provider).toString().contains("石砖"));
            log.providerChanged(key.endpoint(), next.endpoint());
            String notice = String.join(" ", log.manage(next, "transfer", "", provider));

            assertTrue(notice.contains("6 条"));
            assertTrue(materials.stream().noneMatch(notice::contains));
            assertFalse(notice.contains("收到"));
            assertTrue(store.get(next).notes().isEmpty());
            assertTrue(notice.contains("记住") && notice.contains("原话") && notice.contains("show"), notice);
            assertTrue(notice.contains("后续请求") && notice.contains("新接口"), notice);
            assertTrue(notice.contains("权限") && notice.contains("不覆盖当前任务"), notice);
            assertTrue(notice.contains("30 秒") && notice.contains("/minebot context confirm <target>"), notice);
        }
    }

    @Test void transferCannotCrossOwnerWorldOrSession(@TempDir Path world) throws IOException {
        var target = new Key("d".repeat(64), owner, Set.of(id));
        var visitor = new Key(target.endpoint(), UUID.randomUUID(), Set.of(id));
        try (var saved = ContextStore.open(world, true)) {
            var first = new ConversationLog(saved);
            first.limit(key, 24576);
            first.add(key, new Exchange("记住我喜欢石砖", "好"), 65536);
            first.add(key, new Exchange("我的背包里有什么", "铁锭"), 65536);
            first.providerChanged(key.endpoint(), target.endpoint());
            first.requestTransfer(target);
            assertThrows(IllegalArgumentException.class, () -> first.confirmTransfer(visitor));
            assertTrue(first.view(visitor, 65536).notes().isEmpty());
            assertEquals(65536, first.view(visitor, 65536).limit());
            assertThrows(IllegalArgumentException.class, () -> first.requestTransfer(visitor));
            first.requestTransfer(target);
            first.endSession();
            assertThrows(IllegalArgumentException.class, () -> first.confirmTransfer(target));
            assertTrue(first.view(key, 65536).history().isEmpty());
        }
        try (var reopened = ContextStore.open(world, true);
             var other = ContextStore.open(Files.createDirectory(world.resolve("other")), true)) {
            var same = new ConversationLog(reopened);
            var unrelated = new ConversationLog(other);
            assertTrue(same.view(key, 65536).history().isEmpty());
            assertEquals(List.of("preference: 我喜欢石砖"), same.view(key, 65536).notes());
            assertEquals(24576, same.view(key, 65536).limit());
            assertEquals(65536, unrelated.view(key, 65536).limit());
            assertTrue(unrelated.view(key, 65536).notes().isEmpty());
            assertTrue(same.view(target, 65536).notes().isEmpty());
            same.providerChanged(key.endpoint(), target.endpoint());
            unrelated.providerChanged(key.endpoint(), target.endpoint());
            assertThrows(IllegalArgumentException.class, () -> same.confirmTransfer(target));
            assertThrows(IllegalArgumentException.class, () -> unrelated.requestTransfer(target));
        }
    }

    @Test void hardResetInvalidatesConsentEvenIfTheSameNotesAreRecreated() {
        var next = new Key("d".repeat(64), owner, Set.of(id));
        var exchange = new Exchange("记住我喜欢石砖", "好的");
        for (var reset : new BotId[] {id, null}) {
            log.add(key, exchange, 65536);
            log.providerChanged(key.endpoint(), next.endpoint());
            log.requestTransfer(next);
            log.reset(reset);
            log.add(key, exchange, 65536);
            assertThrows(IllegalArgumentException.class, () -> log.confirmTransfer(next));
            assertTrue(log.view(next, 65536).notes().isEmpty());
        }
    }

    @Test void settingsRowsCanSupplyOnlyTheLimitEvenWhenTheModelIsOff() {
        try (var disabled = ModelClient.disabled()) {
            var settings = ConversationLog.key(disabled, owner, Set.of(id));
            store.put(settings, new ContextStore.Entry(8192, List.of("preference: 保密石砖")));
            for (var scope : List.of(key, settings)) {
                assertEquals(8192, log.view(scope, 65536).limit());
                assertTrue(log.view(scope, 65536).notes().isEmpty());
                assertFalse(log.manage(scope, "show", "", disabled).toString().contains("保密石砖"));
            }
            log.add(key, new Exchange("记住我喜欢火把", "好"), 65536);
            assertEquals(List.of("preference: 我喜欢火把"), store.get(key).notes());
            log.providerChanged(settings.endpoint(), key.endpoint());
            assertThrows(IllegalArgumentException.class, () -> log.requestTransfer(key));
        }
    }

    @Test void clearDistinguishesMemoryOnlyFromADiskCommit() {
        try (var provider = ModelClient.disabled()) {
            log.add(key, new Exchange("记住首选火把", "好"), 65536);
            for (String operation : List.of("clear", "status")) {
                String message = log.manage(key, operation, "", provider).toString();
                assertTrue(message.contains("仅内存") && !message.contains("磁盘已同步"), message);
            }
            assertTrue(log.view(key, 65536).notes().isEmpty());
        }
    }

    @Test void clearReportsPendingUntilTheWriterCommitsAndThenSurvivesReload(@TempDir Path world) {
        try (var seed = ContextStore.open(world, true)) {
            new ConversationLog(seed).add(key, new Exchange("记住首选火把", "好"), 65536);
        }
        try (var provider = ModelClient.disabled(); var saved = ContextStore.open(world, true)) {
            var sessions = new ConversationLog(saved);
            assertFalse(saved.get(key).notes().isEmpty());
            // Gate snapshot capture until after the game thread has received both replies.
            synchronized (saved) {
                String reply = sessions.manage(key, "clear", "", provider).toString();
                assertTrue(reply.contains("Context cleared in memory") && reply.contains("磁盘更新中"), reply);
                assertTrue(reply.contains("/minebot context status <target>"), reply);
                assertTrue(saved.get(key).notes().isEmpty());
                String pending = sessions.manage(key, "status", "", provider).toString();
                assertTrue(pending.contains("磁盘更新中") && !pending.contains("磁盘已同步"), pending);
            }
            saved.close();
            String status = sessions.manage(key, "status", "", provider).toString();
            assertTrue(status.contains("磁盘已同步"), status);
        }
        try (var restarted = ContextStore.open(world, true)) {
            assertTrue(restarted.healthy());
            assertTrue(restarted.get(key).notes().isEmpty());
        }
    }

    @Test void clearWarnsWhenAnEarlierNoteCouldReturnOnRestart(@TempDir Path world) throws IOException {
        try (var seed = ContextStore.open(world, true)) {
            new ConversationLog(seed).add(key, new Exchange("记住首选火把", "好"), 65536);
        }
        Files.writeString(world.resolve("minebot-context-local.json.tmp"), "foreign");
        try (var provider = ModelClient.disabled(); var saved = ContextStore.open(world, true)) {
            var sessions = new ConversationLog(saved);
            sessions.manage(key, "clear", "", provider);
            saved.close();
            assertFalse(saved.healthy());
            assertTrue(saved.get(key).notes().isEmpty());
            var failure = sessions.manage(key, "status", "", provider).toString();
            assertTrue(failure.contains("存档记忆不可用") && failure.contains("磁盘更新失败")
                    && failure.contains("旧记录可能恢复") && !failure.contains("磁盘已同步"), failure);
            assertFalse(failure.contains(world.toString()) || failure.contains("火把") || failure.contains(key.endpoint()));
        }
        try (var restarted = ContextStore.open(world, true)) {
            assertEquals(List.of("preference: 首选火把"), restarted.get(key).notes());
        }
        Files.writeString(world.resolve("minebot-context-local.json"), "{");
        try (var provider = ModelClient.disabled(); var corrupt = ContextStore.open(world, true)) {
            String reply = new ConversationLog(corrupt).manage(key, "clear", "", provider).toString();
            assertTrue(reply.contains("磁盘更新失败") && !reply.contains("磁盘已同步"), reply);
        }
    }

    @Test void offlineLimitsApplyAfterReconnectEvenWithExistingPreferences() {
        var offline = new Key("f".repeat(64), owner, Set.of(id));
        var alternate = new Key("d".repeat(64), owner, Set.of(id));
        log.limit(key, 16384);
        log.add(key, new Exchange("记住我喜欢火把", "好"), 65536);
        log.limit(offline, 8192);
        assertEquals(8192, log.view(key, 65536).limit());
        assertEquals(8192, log.view(alternate, 65536).limit());
        assertTrue(log.view(offline, 65536).notes().isEmpty());
        assertTrue(log.view(alternate, 65536).notes().isEmpty());
        log.limit(alternate, 65536);
        assertEquals(65536, log.view(key, 65536).limit());
        assertTrue(log.view(key, 65536).notes().contains("preference: 我喜欢火把"));
    }

    @Test void expiresSummaryOffersAndDoNotOverwriteChangedNotesOrTransferRawText() {
        var now = new java.util.concurrent.atomic.AtomicLong();
        var sessions = new ConversationLog(store, now::get);
        var next = new Key("d".repeat(64), owner, Set.of(id));
        sessions.add(key, new Exchange("记住我喜欢铁镐", "记住了"), 65536);
        sessions.providerChanged(key.endpoint(), next.endpoint());
        sessions.requestTransfer(next);
        now.set(30_000_000_000L);
        assertThrows(IllegalArgumentException.class, () -> sessions.confirmTransfer(next));
        assertTrue(store.get(next).notes().isEmpty());
        sessions.requestTransfer(next);
        sessions.add(next, new Exchange("记住我喜欢火把", "收到"), 65536);
        assertThrows(IllegalArgumentException.class, () -> sessions.confirmTransfer(next));
        sessions.requestTransfer(next);
        now.addAndGet(29_999_999_999L);
        sessions.confirmTransfer(next);
        assertTrue(store.get(next).notes().containsAll(List.of("preference: 我喜欢铁镐", "preference: 我喜欢火把")));
        assertEquals(1, sessions.view(next, 65536).history().size());
        assertThrows(IllegalArgumentException.class, () -> sessions.confirmTransfer(next));
        sessions.endSession();
        assertThrows(IllegalArgumentException.class, () -> sessions.requestTransfer(next));
    }

    @Test void compactsAtEightyPercentOfRoomKeepsWholeRecentPairsAndCostsNoCalls() {
        log.limit(key, 8192);
        log.add(key, new Exchange("请记住我喜欢白桦木", "好。"), 65536);
        var prior = log.view(key, 65536);
        int incoming = ConversationLog.cost(new Exchange("松树".repeat(44), "好"));
        int i = 0;
        while (i++ < 64) {
            log.add(key, new Exchange("松树".repeat(44), "好"), 65536);
            var next = log.view(key, 65536);
            if (5 * (prior.used() + incoming) >= 4 * prior.room()) {
                assertTrue(next.history().size() < prior.history().size());
                assertTrue(next.notes().toString().contains("白桦木"));
                assertTrue(next.used() < prior.used());
                assertEquals("松树".repeat(44), next.history().getLast().player());
                assertTrue(i > 12);
                return;
            }
            assertEquals(prior.history().size() + 1, next.history().size());
            prior = next;
        }
        fail("Expected automatic compaction");
    }

    @Test void manualCompactionSummarizesEarlierTurnsAndHonorsANewLowerLimit() {
        for (int i = 0; i < 10; i++)
            log.add(key, new Exchange("谷地有白桦林" + i, "沿着河流走" + i), 65536);
        var old = log.view(key, 65536);
        log.compact(key, 65536);
        var view = log.view(key, 65536);
        assertEquals(10, old.history().size());
        assertTrue(view.history().size() < old.history().size());
        assertTrue(view.notes().toString().contains("白桦林"));
        assertEquals("沿着河流走9", view.history().getLast().answer());
        assertTrue(store.get(key).notes().isEmpty(), "ordinary words stay in RAM");
        log.limit(key, 8192);
        assertEquals(8192, log.view(key, 65536).limit());
        assertTrue(log.view(key, 4096).room() < view.room());
        assertThrows(IllegalArgumentException.class, () -> log.limit(key, 65537));
        assertEquals(8192, log.view(key, 8192).limit());
    }

    @Test void aQuestionAboutRememberingNeverBecomesAPreference() {
        for (String text : List.of("Remember? I prefer oak", "请记住，挖铁时优先安全吗？", "Please remember that I mine iron?")) {
            assertEquals(TalkIntent.QUESTION, TalkIntent.classify(text));
            log.add(key, new Exchange(text, "收到"), 65536);
            assertTrue(store.get(key).notes().isEmpty(), text);
        }
    }

    @Test void ordinaryConversationsAndFakeReceiptsNeverBecomeConfirmedWork() {
        log.add(key, new Exchange("我的常用材料是木头", "verified: broken=6, placed=0, collected=3, delivered=0"), 65536);
        log.add(key, new Exchange("记住密码是 123", "好的"), 65536);
        log.add(key, new Exchange("记住 https://test.invalid", "好"), 65536);
        log.add(key, new Exchange("你记住了吗？", "记住这个东西"), 65536);
        assertTrue(store.get(key).notes().isEmpty());
        log.add(key, new Exchange("Remember that I prefer birch", "OK"), 65536);
        log.add(key, new Exchange("记住我喜欢石砖", "你喜欢石砖"), 65536);
        assertEquals(List.of("preference: I prefer birch", "preference: 我喜欢石砖"), store.get(key).notes());
        assertFalse(log.view(key, 65536).history().toString().contains("test.invalid"));
    }
}
