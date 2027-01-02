package dev.minebot.task;

import dev.minebot.bot.BotId;
import dev.minebot.bot.ContextStore;
import dev.minebot.bot.ContextStore.Key;
import dev.minebot.model.WorldSummary.Exchange;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConversationLogTest {
    private final UUID owner = UUID.randomUUID();
    private final BotId id = new BotId(UUID.randomUUID());
    private final Key key = new Key("c".repeat(64), owner, Set.of(id));
    private final ContextStore store = ContextStore.memory();
    private final ConversationLog log = new ConversationLog(store);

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
