package dev.minebot.model;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkLimitsTest {
    @Test void reductionsExcludeExtraWorkQuestionsPersonalFactsAndConflictingUnits() {
        var mine = WorkLimits.parse("mine six iron blocks");
        for (String text : List.of("5", "5 more blocks", "5 blocks total?", "5 blocks total or 4 blocks total",
                "5.5 blocks total", "6 blocks total", "8 blocks total", "0 blocks total",
                "I have 5 blocks total", "我有五块就够了", "记住总共五块就够了", "总共三格就够了"))
            assertFalse(mine.lowersTotal(text), text);
        assertTrue(WorkLimits.parse("搭五格桥").lowersTotal("总共三格就够了"));
        assertEquals(WorkLimits.NONE, mine.clarified("mine six iron blocks", "总共三格就够了", true));
    }

    @Test void explicitTotalsInAClarificationPreserveTheRequestedSkillAndPreviousCap() {
        String mine = "mine eight iron blocks";
        for (String answer : List.of("总共5块就够了", "一共五块就够了。", "5 blocks total", "Five blocks total.")) {
            var updated = WorkLimits.parse(mine).clarified(mine, answer, true);
            assertEquals(new WorkLimits(5, 0, false), updated, answer);
            assertEquals(updated, updated.clarified(mine, "7 blocks total", true));
        }
        String bridge = "搭五格桥";
        assertEquals(new WorkLimits(0, 3, false), WorkLimits.parse(bridge).clarified(bridge, "总共３格就够了", true));
    }
}
