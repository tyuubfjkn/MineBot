package dev.minebot.survival;

import dev.minebot.bot.BotId;
import dev.minebot.display.StatusText;
import dev.minebot.survival.Needs.Kind;
import dev.minebot.task.Outcome.State;
import dev.minebot.task.Step;
import dev.minebot.task.TaskSlot;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NeedsTest {
    private final UUID owner = UUID.randomUUID();
    private final TaskSlot slot = new TaskSlot(new BotId(UUID.randomUUID()), () -> {});
    private final Vitals normal = new Vitals(13.700001F, 20, 14);
    private final AtomicLong now = new AtomicLong();
    private final Needs needs = new Needs(now::get);

    @Test void compactOwnerStatusPreservesReasonAndPending() {
        assertTrue(StatusText.details(slot, normal, "NONE").contains("13.7/20"));
        slot.interrupt("target changed");
        slot.begin(UUID.randomUUID());
        var details = StatusText.details(slot, normal, "NONE");
        assertTrue(details.contains("target changed") && details.contains("pending"), details);
    }

    @Test void askOnceResumeOnlyRemaining() {
        var ticket = slot.begin(UUID.randomUUID());
        var stock = new AtomicInteger(2);
        var placements = new AtomicInteger();
        assertTrue(slot.accept(ticket, List.of(new Step("bridge", "original", 5))));
        assertTrue(slot.pauseForSupplies(ticket, owner, 0,
                left -> Needs.bridge(left, stock.get()), () -> true));
        var paused = slot.pause().orElseThrow();
        assertEquals(State.BLOCKED, slot.outcome().state());
        assertEquals("MISSING_SUPPLIES", slot.outcome().reason());
        assertEquals(3, paused.gaps().get(Kind.COBBLESTONE));
        int requests = 0;
        for (int tick = 0; tick <= 1_201; tick++) {
            var request = Needs.describe(needs.requests(paused.gaps()));
            if (!request.isEmpty()) {
                assertTrue(request.contains("3 more cobblestone"), request);
                requests++;
            }
            now.addAndGet(50);
            slot.runIfCurrent(ticket, placements::incrementAndGet);
        }
        stock.set(4);
        assertEquals(1, paused.gaps().get(Kind.COBBLESTONE));
        assertTrue(needs.requests(paused.gaps()).isEmpty());
        assertFalse(paused.resume(owner, ticket));
        stock.set(5);
        assertTrue(paused.gaps().isEmpty());
        assertEquals(1, requests);
        assertEquals(0, placements.get());
        assertFalse(paused.resume(UUID.randomUUID(), ticket));
        assertFalse(paused.resume(owner, null));
        assertEquals(State.BLOCKED, slot.outcome().state());
        assertTrue(paused.resume(owner, ticket));
        assertEquals(State.AWAIT_CONFIRM, slot.outcome().state());
        assertFalse(paused.resume(owner, ticket));
        assertFalse(slot.isCurrent(ticket));
    }

    @Test void onlyNewTaskRequestsEarnAnotherReadyForTheSamePause() {
        var ticket = slot.begin(UUID.randomUUID());
        var gaps = new EnumMap<Kind, Integer>(Kind.class);
        gaps.put(Kind.PICKAXE, 1);
        assertTrue(slot.accept(ticket, List.of(new Step("mine_iron", "ore", 2))));
        assertTrue(slot.pauseForSupplies(ticket, owner, 0, left -> gaps, () -> true));
        var pause = slot.pause().orElseThrow();
        assertFalse(pause.notifyReady(gaps, needs.requests(gaps)));
        gaps.clear();
        assertTrue(pause.notifyReady(gaps, needs.requests(gaps)));
        assertFalse(pause.notifyReady(gaps, needs.requests(gaps)));

        now.set(59_999);
        gaps.put(Kind.PICKAXE, 1);
        var foodOnly = needs.requests(Map.of(Kind.PICKAXE, 1, Kind.FOOD, 1));
        assertEquals(Map.of(Kind.FOOD, 1), foodOnly);
        assertFalse(pause.notifyReady(gaps, foodOnly));
        gaps.clear();
        assertFalse(pause.notifyReady(gaps, needs.requests(gaps)), "Food request reset mining Ready during cooldown");

        now.set(60_000);
        gaps.put(Kind.PICKAXE, 1);
        gaps.put(Kind.SPACE, 1);
        var combined = needs.requests(gaps);
        assertEquals(Map.of(Kind.PICKAXE, 1, Kind.SPACE, 1), combined);
        assertFalse(pause.notifyReady(gaps, combined));
        gaps.remove(Kind.PICKAXE);
        assertFalse(pause.notifyReady(gaps, needs.requests(gaps)), "Partial refill");
        gaps.clear();
        assertTrue(pause.notifyReady(gaps, needs.requests(gaps)), "Second refill after a fresh request");
        assertFalse(pause.notifyReady(gaps, needs.requests(gaps)));
        assertEquals(State.BLOCKED, slot.outcome().state());
    }

    @Test void recoveryAndCooldownBothRequiredPerGapAndCompanion() {
        var low = Map.of(Kind.FOOD, 1);
        assertFalse(needs.requests(low).isEmpty());
        assertFalse(new Needs(now::get).requests(low).isEmpty());
        assertTrue(needs.requests(Map.of()).isEmpty());
        now.set(59_999);
        assertTrue(needs.requests(low).isEmpty());
        assertEquals(Map.of(Kind.HEALTH, 1), needs.requests(Map.of(Kind.FOOD, 1, Kind.HEALTH, 1)));
        needs.requests(Map.of());
        now.set(60_000);
        assertFalse(needs.requests(low).isEmpty());
        now.set(180_000);
        assertTrue(needs.requests(low).isEmpty());
    }

    @Test void resumeKeepsOnlyConfirmedProgressAndRejectsOldInputs() {
        var ticket = slot.begin(UUID.randomUUID());
        var available = new AtomicInteger();
        var work = List.of(new Step("deliver", "owner", 5));
        assertTrue(slot.accept(ticket, work));
        assertTrue(slot.pauseForSupplies(ticket, owner, 2,
                left -> Needs.delivery(left, available.get()), () -> true));
        var paused = slot.pause().orElseThrow();
        assertEquals(3, paused.gaps().get(Kind.DROPS));
        available.set(3);
        assertTrue(paused.resume(owner, ticket));
        assertEquals(State.RUNNING, slot.outcome().state());
        assertEquals(2, slot.outcome().completed());
        assertTrue(StatusText.details(slot, normal, "NONE").contains("Delivering 2/5"));
        assertEquals(work, slot.plan());
        assertFalse(slot.isCurrent(ticket));
        assertTrue(slot.isCurrent(slot.active().orElseThrow()));
    }

    @Test void partialBridgeRepromptsForOnlyUnfinishedBlocks() {
        var ticket = slot.begin(UUID.randomUUID());
        var count = new AtomicInteger(1);
        assertTrue(slot.accept(ticket, List.of(new Step("bridge", "original", 5))));
        assertTrue(slot.pauseForSupplies(ticket, owner, 2,
                left -> Needs.bridge(left, count.get()), () -> true));
        var pause = slot.pause().orElseThrow();
        assertEquals(2, pause.gaps().get(Kind.COBBLESTONE));
        count.set(3);
        assertTrue(pause.resume(owner, ticket));
        assertEquals(State.AWAIT_CONFIRM, slot.outcome().state());
        assertEquals(2, slot.outcome().completed());
        assertTrue(StatusText.details(slot, normal, "NONE").contains("Bridge 2/5"));
        assertFalse(slot.isCurrent(slot.active().orElseThrow()));
    }

    @Test void cancelledOrSupersededPausesNeverResume() {
        for (Runnable revoke : List.<Runnable>of(slot::stop, slot::waitHere, () -> slot.begin(UUID.randomUUID()),
                () -> slot.interrupt("damage"), slot::yieldToPlayer, () -> slot.transition("death"))) {
            var ticket = slot.begin(UUID.randomUUID());
            assertTrue(slot.accept(ticket, List.of(new Step("mine_iron", "ore", 1))));
            boolean[] equipped = {false};
            assertTrue(slot.pauseForSupplies(ticket, owner, 0,
                    left -> equipped[0] ? Map.of() : Map.of(Kind.PICKAXE, 1), () -> true));
            var paused = slot.pause().orElseThrow();
            revoke.run();
            equipped[0] = true;
            assertFalse(paused.notifyReady(Map.of(), Map.of()));
            assertFalse(paused.resume(owner, ticket));
            assertFalse(slot.isCurrent(ticket));
            assertTrue(slot.pause().isEmpty());
        }
    }

    @Test void targetLossOrReentrantStopPermanentlyRetiresPause() {
        for (boolean stop : List.of(false, true)) {
            var ticket = slot.begin(UUID.randomUUID());
            assertTrue(slot.accept(ticket, List.of(new Step("mine_iron", "ore", 1))));
            boolean[] ready = {false};
            assertTrue(slot.pauseForSupplies(ticket, owner, 0,
                    left -> ready[0] ? Map.of() : Map.of(Kind.SPACE, 1), () -> {
                        if (ready[0] && stop) slot.stop();
                        return !ready[0] || stop;
                    }));
            var paused = slot.pause().orElseThrow();
            ready[0] = true;
            assertFalse(paused.resume(owner, ticket));
            assertTrue(slot.pause().isEmpty());
            assertEquals(State.CANCELLED, slot.outcome().state());
        }
    }
}
