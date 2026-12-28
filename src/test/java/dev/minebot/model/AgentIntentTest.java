package dev.minebot.model;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AgentIntentTest {
    @Test void onlyAnImperativeInTheSameClauseCanSetTheCount() {
        for (String text : List.of("I get eight iron blocks from my chest every day. Mine iron.",
                "I mine eight iron blocks every day. Mine iron.", "I collect eight iron. Mine iron.",
                "I build a five-block bridge on Mondays. Build a bridge.",
                "Get eight iron blocks from my chest. Mine iron.", "Fetch eight iron blocks. Mine iron.",
                "我每天挖八块铁矿，帮我挖铁", "我把那八块挖了，帮我挖铁", "他们搭五格桥，请帮我搭桥")) {
            var cap = WorkLimits.parse(text);
            assertTrue(cap.iron() + cap.bridge() <= 1, text);
        }
        assertEquals(3, WorkLimits.parse("Could you please mine three blocks from this iron vein?").iron());
        assertEquals(3, WorkLimits.parse("请帮我把那三块挖了送过来").iron());
        assertEquals(3, WorkLimits.parse("在这搭三格直桥").bridge());
        assertEquals(3, WorkLimits.parse("请在这里帮我挖三块铁矿").iron());
    }

    @Test void nearbyDescriptionsNeverBecomeWorkCountsWithoutAnAssociatedAction() {
        for (String text : List.of("There are eight iron picks in my chest. Mine iron.",
                "箱子里放了八个铁镐，帮我挖铁", "背包里有足足八块铁矿石，帮我挖点矿。",
                "A sign displays eight iron ore blocks. Mine some iron.",
                "Six iron blocks remain in storage. Can you mine some more?",
                "There is a five-block bridge. Build a bridge.", "附近三格的桥被拆了，帮我搭桥",
                "挖矿之前见过八个铁块", "My old bridge was 4 blocks long. Build me a bridge.")) {
            var cap = WorkLimits.parse(text);
            assertTrue(cap.iron() + cap.bridge() <= 1, text);
        }
        assertEquals(3, WorkLimits.parse("Mine three").iron());
        assertEquals(3, WorkLimits.parse("帮我采三块铁矿").iron());
        assertEquals(3, WorkLimits.parse("Bridge three blocks").bridge());
        assertEquals(3, WorkLimits.parse("build a three-block bridge").bridge());
    }

    @Test void aRejectedAnswerNeverErasesTheOriginalExplicitCeiling() {
        String goal = "Mine two";
        var rejected = WorkLimits.parse(goal).clarified(goal, "9", false);
        assertEquals(0, rejected.iron());
        assertEquals(2, rejected.clarified(goal, "8", false).iron());
        String bridge = "搭三格桥";
        var invalid = WorkLimits.parse(bridge).clarified(bridge, "六格", false);
        assertEquals(0, invalid.bridge());
        assertEquals(3, invalid.clarified(bridge, "五格", false).bridge());
    }

    @Test void unrelatedObjectsAndPersonalFactsCannotGrantQuantity() {
        for (String text : List.of("我有八个苹果，帮我挖铁", "I am level 8. Mine iron.",
                "I am level 8, build a bridge.", "我有五个苹果搭桥", "昨天挖矿，今天我有八个苹果",
                "我有八个铁镐，帮我挖铁", "I have eight iron picks. Mine iron.",
                "I have eight iron blocks. Mine iron.", "我已有八块铁矿，请继续挖铁。",
                "I have eight blocks of dirt, mine iron.", "我有八块面包帮我挖矿", "我有八个苹果，帮我挖三块铁矿")) {
            var cap = WorkLimits.parse(text);
            assertTrue(cap.iron() + cap.bridge() <= 1, text);
        }
        assertEquals(3, WorkLimits.parse("把那三块挖了送过来").iron());
        assertEquals(3, WorkLimits.parse("I have a pickaxe. Please mine three iron blocks.").iron());
        assertEquals(3, WorkLimits.parse("Mine three blocks from this iron vein, then come back and give me the drops.").iron());
    }

    @Test void semanticDecisionsStayWithTheModelWithinAnIndependentFiniteBound() {
        for (var text : List.of("挖两块", "这里能挖２块吗？", "挖二块铁矿", "采集2个铁矿", "帮忙挖兩塊鐵礦",
                "Please bring two iron ore blocks", "mine 2", "dig out two blocks here.")) {
            assertEquals(2, WorkLimits.parse(text).iron(), text);
        }
        for (var text : List.of("搭三格桥", "请搭一座三格的圆石桥", "build a 3-block bridge",
                "Can you make a bridge three blocks long?", "搭桥 3 格")) {
            assertEquals(3, WorkLimits.parse(text).bridge(), text);
        }
        assertEquals(1, WorkLimits.parse("先挖点铁矿带回来").iron());
        assertTrue(WorkLimits.parse("给我搭一座桥").defaulted());
        assertEquals(1, WorkLimits.parse("build a bridge").bridge());
        assertEquals(8, WorkLimits.parse("mine eight ore").iron());
        assertEquals(5, WorkLimits.parse("搭五格桥").bridge());
    }

    @Test void conflictingQuantitiesAndUnrelatedNumbersNeverIncreaseAWorkLimit() {
        for (var text : List.of("别挖三块铁矿", "我不想你挖矿", "不要搭桥", "Don't mine the iron.",
                "Never mine", "do not build a bridge", "搭六格桥", "挖九块铁矿", "mine zero blocks",
                "mine a dozen iron blocks", "mine ten", "挖二十块铁矿", "挖两块还是三块铁矿",
                "mine 2 or 3 ore", "Mine 2.5 iron", "挖-2块铁矿", "mine 9", "mine 3 stacks of iron",
                "mine 4 diamonds", "mine iron in 2 minutes", "挖3组铁矿", "3分钟后挖矿",
                "挖八块并搭桥", "I have 7 torches. Mine iron.", "你好，附近安全吗？")) {
            var bound = WorkLimits.parse(text);
            assertEquals(0, bound.iron() + bound.bridge(), text);
        }
    }

    @Test void freeTextIsPreservedAndSuspectedCredentialsAreNotAdmitted() {
        String text = "这里 安全吗？  Can you see any danger, Nova?";
        assertEquals(text, IntentInput.talk(text));
        for (var invalid : List.of("", " ", "hello\nworld", "Bearer abcdef0123456789",
                "api_key = sample", "sk-proj-fixtureNotARealKey01234567890", "密钥：abc123",
                "https://user:pass@example.com", "x".repeat(4097), "\udc00"))
            assertThrows(IllegalArgumentException.class, () -> IntentInput.talk(invalid));
    }
}
