package dev.minebot.task;

import dev.minebot.bot.BotId;
import dev.minebot.survival.LawPolicy;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ActionReceiptsTest {
    private final TaskSlot slot = new TaskSlot(new BotId(UUID.randomUUID()), () -> {});
    private final UUID run = UUID.randomUUID();

    @Test void refusedCandidateCannotExpireAValidPlanOrReuseItsKey() {
        var initial = slot.begin(run);
        assertTrue(slot.accept(initial, List.of(new Step("follow", "owner", 0))));
        long before = slot.version();
        var refused = slot.prepare(run);
        slot.abandon(refused);
        assertEquals(before, slot.version());
        assertTrue(slot.isCurrent(initial));
        var accepted = slot.prepare(run);
        assertNotEquals(refused, accepted);
        assertTrue(slot.promote(accepted, List.of()));
        assertNotEquals(before, slot.version());
    }

    @Test void neverDoubleCountsAcrossStepsAndReplans() {
        var initial = slot.begin(run);
        assertTrue(slot.accept(initial, List.of(new Step("mine_iron", "pointed", 2),
                new Step("return_to_owner", "owner", 0), new Step("deliver", "owner", 0))));
        assertTrue(slot.progress(initial, 1));
        assertTrue(slot.progress(initial, 1));
        assertTrue(slot.progress(initial, 2));
        assertTrue(slot.finish(initial, Outcome.State.DONE, "done"));
        assertEquals(2, slot.receipts().broken());
        assertFalse(slot.progress(initial, 2));
        assertTrue(slot.finish(slot.active().orElseThrow(), Outcome.State.DONE, "done"));
        var delivery = slot.active().orElseThrow();
        slot.deliveryAmount(delivery, 3);
        assertTrue(slot.progress(delivery, 3));
        assertTrue(slot.finish(delivery, Outcome.State.DONE, "done"));
        assertEquals(2, slot.receipts().broken());
        assertEquals(3, slot.receipts().delivered());
        assertTrue(slot.accept(slot.begin(run), List.of(new Step("mine_iron", "pointed", 1))));
        assertTrue(slot.progress(slot.active().orElseThrow(), 1));
        assertEquals(3, slot.receipts().broken());
        var next = slot.begin(UUID.randomUUID());
        assertTrue(slot.accept(next, List.of(new Step("bridge", "pointed", 2))));
        assertEquals(0, slot.receipts().broken());
        assertEquals(0, slot.receipts().delivered());
        assertTrue(slot.progress(next, 2));
        assertEquals(2, slot.receipts().placed());
    }

    @Test void observingATalkTargetDoesNotPromoteOrReplaceAnActiveOrder() {
        var first = slot.begin(run);
        assertTrue(slot.accept(first, List.of(new Step("follow", "owner", 0))));
        var sample = slot.sample(run);
        assertNotEquals(first, sample);
        assertNotEquals(slot.sample(run), sample);
        assertFalse(slot.isCurrent(sample));
        assertFalse(slot.accept(sample, List.of(new Step("follow", "owner", 0))));
        assertTrue(slot.isCurrent(first));
        assertTrue(slot.pending().isEmpty());
    }

    @Test void holdIsARealBoundedSkillAndNeverAnInternalInput() {
        for (var count : List.of(1, 3, 10)) assertTrue(LawPolicy.order(new Step("hold", "self", count)));
        for (var count : List.of(-1, 0, 11)) assertFalse(LawPolicy.order(new Step("hold", "self", count)));
        assertFalse(LawPolicy.order(new Step("hold", "owner", 1)));
        assertFalse(LawPolicy.order(new Step("break", "self", 1)));
    }
}
