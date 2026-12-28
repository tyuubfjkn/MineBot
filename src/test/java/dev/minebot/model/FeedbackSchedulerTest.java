package dev.minebot.model;

import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import static dev.minebot.model.WorldSummary.Event.*;
import static org.junit.jupiter.api.Assertions.*;

class FeedbackSchedulerTest {
    @Test void usesActiveTicksAndNeverMovesThePeriodicDeadlineForAnEvent() {
        var clock = new FeedbackScheduler();
        var sent = new ArrayList<Integer>();
        for (int tick = 0; tick <= 620; tick++) {
            if (tick > 0) clock.advance();
            if (clock.due()) {
                sent.add(tick / 20);
                clock.sent();
            }
        }
        assertEquals(4, sent.size());
        assertEquals(java.util.List.of(0, 10, 20, 30), sent);
        clock.event(DAMAGED);
        assertTrue(clock.due());
        clock.sent();
        for (int i = 0; i < 39; i++) {
            clock.advance();
            clock.event(HOSTILE_NEARBY);
            assertFalse(clock.due());
        }
        clock.advance();
        assertTrue(clock.due());
        assertEquals(java.util.List.of(HOSTILE_NEARBY), clock.events());
        clock.sent();
        for (int i = 0; i < 140; i++) clock.advance();
        assertTrue(clock.due());
    }

    @Test void slowTurnCollapsesMissedEventsAndPeriodsIntoOneRefresh() {
        var clock = new FeedbackScheduler();
        clock.sent();
        for (int i = 0; i < 500; i++) {
            clock.advance();
            clock.event(DAMAGED);
        }
        assertTrue(clock.due());
        assertEquals(1, clock.events().size());
        clock.sent();
        assertFalse(clock.due());
        for (int i = 0; i < 100; i++) clock.advance();
        assertTrue(clock.due());
        clock.sent();
        clock.nextSegment();
        assertTrue(clock.due());
        clock.sent();
        assertFalse(clock.due());
    }

    @Test void invalidSettingsLeaveTheScheduleAlone() {
        var clock = new FeedbackScheduler();
        clock.sent();
        clock.interval(5);
        assertThrows(IllegalArgumentException.class, () -> clock.interval(4));
        assertThrows(IllegalArgumentException.class, () -> clock.interval(61));
        for (int i = 0; i < 99; i++) clock.advance();
        assertFalse(clock.due());
        clock.advance();
        assertTrue(clock.due());
        clock.sent();
        clock.interval(60);
        for (int i = 0; i < 1199; i++) clock.advance();
        assertFalse(clock.due());
        clock.advance();
        assertTrue(clock.due());
    }
}
