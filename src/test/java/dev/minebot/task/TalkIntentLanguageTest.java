package dev.minebot.task;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TalkIntentLanguageTest {
    @Test void standalonePausesAndCancellationsStopLocally() {
        for (String text : new String[]{"停止一下", "不用跟了", "不挖了", "停一停", "暂停一下",
                "请先停一停吧！", "你不用再跟着我了。", "先不挖铁矿了", "不搭桥了"})
            assertEquals(TalkIntent.STOP, TalkIntent.classify(text), text);
    }

    @Test void progressWithoutPunctuationDoesNotAuthorizeMining() {
        for (String text : new String[]{"你挖了多少铁", "已经挖了几块铁矿石", "你挖到多少块铁了", "还剩多少铁"})
            assertEquals(TalkIntent.QUESTION, TalkIntent.classify(text), text);
    }

    @Test void locationsWithoutPunctuationDoNotAuthorizeWork() {
        for (String text : new String[]{"铁矿在哪", "铁矿石在哪里呢", "附近的铁矿在哪儿", "桥在哪"})
            assertEquals(TalkIntent.QUESTION, TalkIntent.classify(text), text);
    }

    @Test void quotedConditionalAndNegatedStopsAreNotLocalCancellations() {
        for (String text : new String[]{"不要停止", "不用停", "如果不挖了会怎样", "停止一下是什么意思",
                "“停一停”", "不用跟了吗", "不挖了？", "停一停然后跟我"})
            assertNotEquals(TalkIntent.STOP, TalkIntent.classify(text), text);
        assertEquals(TalkIntent.WITHDRAW, TalkIntent.classify("不要挖钻石"));
        assertTrue(TalkIntent.keepsGoing("不用停"));
    }

    @Test void confirmingWhetherWorkHasStoppedDoesNotWithdrawTheOrder() {
        for (String text : new String[]{"不挖了？", "不用跟了吗？", "你不挖矿了么?", "不搭桥了??", "不用跟了？"})
            assertEquals(TalkIntent.QUESTION, TalkIntent.classify(text), text);
    }

    @Test void replacementAndPoliteRequestsKeepTheirExistingMeaning() {
        assertEquals(TalkIntent.UNCLEAR, TalkIntent.classify("换一个"));
        assertEquals(TalkIntent.ORDER, TalkIntent.classify("帮我挖三块铁？"));
        assertEquals(TalkIntent.ORDER, TalkIntent.classify("改去搭桥"));
        assertEquals(TalkIntent.ORDER, TalkIntent.classify("挖几块铁"));
    }
}
