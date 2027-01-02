package dev.minebot.task;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TalkIntentLanguageTest {
    @Test void rememberedAdviceIsAlwaysBackgroundEvenWithAnActionOrWithdrawal() {
        for (String text : new String[]{"记住，挖铁时优先安全", "请记住，挖铁时优先安全", "帮我记住挖铁时要小心",
                "记一下搭桥时用石砖", "请帮我记住，遇到僵尸不要挖铁", "Please remember that I like to mine iron",
                "請記住，跟我時保持距離", "記一下，不要跟我", "請幫我記一下，挖兩塊鐵", "Remember not to follow me",
                "请记住，挖八块铁？", "Please remember to stop mining"}) {
            assertEquals(TalkIntent.QUESTION, TalkIntent.classify(text), text);
            assertFalse(TalkIntent.keepsGoing(text), text);
        }
        assertEquals(TalkIntent.ORDER, TalkIntent.classify("请挖两块铁"));
        assertEquals(TalkIntent.STOP, TalkIntent.classify("停止"));
    }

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

    @Test void politeInformationRequestsDoNotAuthorizeWork() {
        for (String text : new String[]{"请问铁矿在哪里？", "请问一下，铁矿在哪里", "请 问 铁矿 在 哪里 ？",
                "请告诉我桥在哪", "麻烦告诉我你挖了多少铁", "请问铁矿怎么找", "请问 附近有铁矿吗？"})
            assertEquals(TalkIntent.QUESTION, TalkIntent.classify(text), text);
        assertEquals(TalkIntent.ORDER, TalkIntent.classify("请挖三块铁？"));
    }

    @Test void onlyWholeNegatedStopsCanContinueAnActivity() {
        for (String text : new String[]{"不要停止跟随我", "请 别 停止 挖矿！", "不要停止搭桥",
                "别停 ，继续跟我", "请不要停  , 继续挖矿", "别停　， 继续搭桥！",
                "Don't stop following me", "Please do not stop mining", "Don’t stop building!"}) {
            assertEquals(TalkIntent.QUESTION, TalkIntent.classify(text), text);
            assertTrue(TalkIntent.keepsGoing(text), text);
        }
        for (String text : new String[]{"停止跟随我", "取消挖矿", "不要跟随我", "stop building"})
            assertEquals(TalkIntent.STOP, TalkIntent.classify(text), text);
        for (String text : new String[]{"“不要停止跟随我”", "如果我说不要停止跟随我", "不要停止跟随我，然后挖矿",
                "别停 ，继续跟我，然后挖矿", "别停 ，继续跟我？",
                "Don't stop mining?", "If I say don't stop mining", "Don't stop mining and build a bridge"}) {
            assertFalse(TalkIntent.keepsGoing(text), text);
            assertNotEquals(TalkIntent.ORDER, TalkIntent.classify(text), text);
        }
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
