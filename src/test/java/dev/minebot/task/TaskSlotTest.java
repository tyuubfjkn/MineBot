package dev.minebot.task;

import dev.minebot.bot.BotId;
import dev.minebot.survival.Needs;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TaskSlotTest {
    private final BotId id = new BotId(UUID.randomUUID());
    private final List<Step> follow = List.of(new Step("follow", "owner", 0));
    private final List<Step> bridge = List.of(new Step("bridge", "pointed", 3));
    private final TaskSlot slot = new TaskSlot(id, () -> {});

    @Test void leavingSurvivalCancelsCurrentAndStaleFollowButNotIndependentWork() {
        var direct = slot.prepare(UUID.randomUUID());
        assertTrue(slot.promote(direct, follow, true));
        assertTrue(slot.accept(direct, follow));
        var late = slot.begin(UUID.randomUUID());
        slot.revokeFollow();
        assertTrue(slot.active().isEmpty());
        assertFalse(slot.accept(late, follow));
        var mining = slot.begin(UUID.randomUUID());
        slot.revokeFollow();
        assertTrue(slot.accept(mining, bridge));
        slot.revokeFollow();
        assertTrue(slot.isCurrent(mining));
        assertTrue(slot.accept(slot.begin(UUID.randomUUID()), follow));
        var replaced = slot.transition("death", true);
        replaced.revokeFollow();
        assertFalse(replaced.followPending());
    }

    @Test void deathRetainsOnlyDirectFollowAndInvalidatesAnOverlappingModelReply() {
        var active = slot.prepare(UUID.randomUUID());
        assertTrue(slot.promote(active, follow, true));
        assertTrue(slot.accept(active, follow));
        var late = slot.begin(UUID.randomUUID());
        assertTrue(slot.continuousFollow());
        var next = slot.transition("death", slot.continuousFollow());
        assertTrue(next.followPending());
        assertFalse(slot.accept(late, bridge));
        assertFalse(next.accept(late, follow));
        next.waitHere();
        assertFalse(next.followPending());
        assertTrue(next.accept(next.begin(UUID.randomUUID()), follow));
        assertFalse(next.continuousFollow(), "model response must not grant persistent follow");
        var issued = next.prepare(UUID.randomUUID());
        assertTrue(next.promote(issued, follow, true));
        assertTrue(next.accept(issued, follow));
        var retry = next.transition("death", next.continuousFollow());
        retry.stop();
        assertFalse(retry.followPending());
        assertTrue(retry.held());
    }

    @Test void deathDoesNotRetainSuppliesOrAFollowAtTheEndOfAnOldPlan() {
        var active = slot.begin(UUID.randomUUID());
        assertTrue(slot.accept(active, List.of(bridge.getFirst(), follow.getFirst())));
        assertTrue(slot.finish(active, Outcome.State.DONE, "done"));
        assertFalse(slot.continuousFollow());
        var mining = slot.begin(UUID.randomUUID());
        assertTrue(slot.accept(mining, bridge));
        assertTrue(slot.pauseForSupplies(mining, UUID.randomUUID(), 0, left -> Needs.bridge(left, 0), () -> true));
        var next = slot.transition("death", slot.continuousFollow());
        assertFalse(next.followPending());
        assertTrue(next.pause().isEmpty());
        assertTrue(slot.pause().isEmpty());
    }

    @Test void cancellingAnInterruptedOrderNeverTouchesTheNewerPendingOrRunningTicket() {
        var old = slot.begin(UUID.randomUUID());
        assertTrue(slot.accept(old, follow));
        var replacement = slot.begin(UUID.randomUUID());
        slot.cancelOrder(old, "cancelled");
        assertTrue(slot.active().isEmpty());
        assertEquals(replacement, slot.pending().orElseThrow());
        assertTrue(slot.accept(replacement, follow));
        slot.cancelOrder(old, "late cancellation");
        assertTrue(slot.isCurrent(replacement));
    }

    @Test void revokeWorkCancelsBridgeConfirmationSupplyPauseAndFutureConstruction() {
        var waiting = slot.begin(UUID.randomUUID());
        assertTrue(slot.accept(waiting, bridge));
        assertTrue(slot.awaitConfirmation(waiting));
        slot.revokeWork();
        assertFalse(slot.confirmBridge(waiting));
        var owner = UUID.randomUUID();
        var blocked = slot.begin(UUID.randomUUID());
        assertTrue(slot.accept(blocked, bridge));
        assertTrue(slot.pauseForSupplies(blocked, owner, 1, left -> Needs.bridge(left, 0), () -> true));
        var pause = slot.pause().orElseThrow();
        slot.revokeWork();
        assertFalse(pause.recheck());
        assertTrue(slot.active().isEmpty());
        var trip = slot.begin(UUID.randomUUID());
        assertTrue(slot.accept(trip, List.of(new Step("return_to_owner", "owner", 0),
                new Step("mine_iron", "pointed", 1))));
        slot.revokeWork();
        assertTrue(slot.plan().isEmpty());
        assertFalse(slot.isCurrent(trip));
    }

    @Test void revokeWorkDropsTargetAndDelayedReplyButKeepsFollow() {
        var active = slot.begin(UUID.randomUUID());
        assertTrue(slot.accept(active, follow));
        var pending = slot.prepare(UUID.randomUUID());
        var retired = new ArrayList<String>();
        assertTrue(slot.trackTarget(pending, () -> retired.add("target")));
        assertTrue(slot.promote(pending, List.of(new Step("bridge_preview", "pointed", 3))));
        assertTrue(slot.onDiscard(pending, () -> retired.add("request")));
        var candidate = slot.prepare(UUID.randomUUID());
        assertTrue(slot.trackTarget(candidate, () -> retired.add("candidate")));
        slot.revokeWork();
        slot.revokeWork();
        assertEquals(3, retired.size());
        assertTrue(retired.containsAll(List.of("request", "target", "candidate")));
        assertFalse(slot.promote(candidate, bridge));
        assertFalse(slot.accept(pending, bridge));
        assertTrue(slot.isCurrent(active));
    }

    @Test void revokeWorkKeepsDeliveryEvenAfterMining() {
        var mine = new Step("mine_iron", "pointed", 1);
        var interrupted = slot.prepare(UUID.randomUUID());
        assertTrue(slot.promote(interrupted, List.of(mine)));
        slot.revokeWork();
        assertFalse(slot.accept(interrupted, List.of(mine)));
        var ticket = slot.begin(UUID.randomUUID());
        assertTrue(slot.trackTarget(ticket, () -> {}));
        var give = new Step("deliver", "owner", 0);
        assertTrue(slot.accept(ticket, List.of(mine, give)));
        assertTrue(slot.finish(ticket, Outcome.State.DONE, "mined"));
        var delivery = slot.active().orElseThrow();
        slot.revokeWork();
        assertTrue(slot.isCurrent(delivery));
        var pending = slot.prepare(UUID.randomUUID());
        assertTrue(slot.promote(pending, List.of(give)));
        slot.revokeWork();
        assertTrue(slot.accept(pending, List.of(give)));
    }

    @Test void onlyAnActualInitialCancellationReportsItsReasonOnce() {
        var ticket = slot.begin(UUID.randomUUID());
        var owner = UUID.randomUUID();
        assertTrue(slot.accept(ticket, bridge));
        var notices = new ArrayList<String>();
        assertFalse(slot.pauseWithReason(ticket, owner, 1, left -> Needs.bridge(left, 2),
                () -> fail("No shortage"), notices::add));
        var checks = new ArrayList<Integer>();
        assertFalse(slot.pauseWithReason(ticket, owner, 1, left -> Needs.bridge(left, 0), () -> {
            checks.add(slot.outcome().completed());
            return "occupied. Placed 1 of 3.";
        }, notices::add));
        assertEquals(List.of(1), checks);
        assertEquals(List.of("occupied. Placed 1 of 3."), notices);
        assertTrue(slot.pause().isEmpty() && slot.active().isEmpty());
    }

    @Test void reentrantStopsCannotSendAStalePauseReceipt() {
        for (boolean beforeCheck : List.of(true, false)) {
            var onRelease = new AtomicReference<Runnable>();
            var current = new TaskSlot(id, () -> {
                var action = onRelease.getAndSet(null);
                if (action != null) action.run();
            });
            var ticket = current.begin(UUID.randomUUID());
            assertTrue(current.accept(ticket, bridge));
            if (beforeCheck) onRelease.set(current::stop);
            assertFalse(current.pauseWithReason(ticket, UUID.randomUUID(), 0, left -> Needs.bridge(left, 0), () -> {
                assertFalse(beforeCheck, "Checked a superseded pause");
                onRelease.set(current::stop);
                return "occupied";
            }, reason -> fail("Reported after stop: " + reason)));
            assertTrue(current.held() && current.pause().isEmpty());
        }
    }

    @Test void supersededCancellationCannotNotifyOnDelayedCheckOrResume() {
        for (boolean resume : List.of(false, true)) for (boolean replace : List.of(false, true)) {
            var onRelease = new AtomicReference<Runnable>();
            var current = new TaskSlot(id, () -> {
                var action = onRelease.getAndSet(null);
                if (action != null) action.run();
            });
            var owner = UUID.randomUUID();
            var ticket = current.begin(UUID.randomUUID());
            assertTrue(current.accept(ticket, bridge));
            var hazard = new AtomicReference<String>();
            assertTrue(current.pauseWithReason(ticket, owner, 1, left -> Needs.bridge(left, 0), hazard::get));
            var paused = current.pause().orElseThrow();
            hazard.set("occupied. Placed 1 of 3.");
            onRelease.set(replace ? () -> assertTrue(current.accept(current.begin(UUID.randomUUID()), follow))
                    : current::stop);
            assertFalse(resume ? paused.resume(owner, ticket) : paused.recheck());
            if (replace) assertEquals(follow, current.plan());
            else assertTrue(current.held());
            assertNull(paused.cancellation(), "A newer order or stop superseded this receipt");
            assertTrue(paused.gaps().isEmpty());
            assertFalse(paused.notifyReady(Map.of(), Map.of()));
        }
    }

    @Test void retiringRequestsReleasesEachTargetExactlyOnce() {
        var closed = new ArrayList<Ticket>();
        var first = slot.begin(UUID.randomUUID());
        assertTrue(slot.trackTarget(first, () -> closed.add(first)));
        var second = slot.begin(first.requestId());
        assertEquals(List.of(first), closed);
        assertTrue(slot.trackTarget(second, () -> closed.add(second)));
        assertTrue(slot.accept(second, List.of(new Step("mine_iron", "pointed", 1))));
        assertEquals(List.of(first), closed);
        assertTrue(slot.finish(second, Outcome.State.DONE, "complete"));
        assertEquals(List.of(first, second), closed);
        var last = slot.begin(first.requestId());
        assertTrue(slot.trackTarget(last, () -> closed.add(last)));
        slot.stop();
        slot.close();
        assertEquals(List.of(first, second, last), closed);
    }

    @Test void onlyExactExecutingTicketMayDriveInput() throws InterruptedException {
        var first = slot.begin(UUID.randomUUID());
        assertFalse(slot.isCurrent(first));
        assertTrue(slot.accept(first, follow));
        var pending = slot.begin(UUID.randomUUID());
        assertTrue(slot.isCurrent(first));
        assertFalse(slot.isCurrent(pending));
        assertFalse(slot.isCurrent(new Ticket(id, first.session() + 1, first.revision(), first.requestId())));
        assertFalse(slot.isCurrent(new Ticket(id, first.session(), first.revision() + 1, first.requestId())));
        assertFalse(slot.isCurrent(new Ticket(id, first.session(), first.revision(), pending.requestId())));
        var error = new AtomicReference<Throwable>();
        Thread.startVirtualThread(() -> {
            try { slot.isCurrent(first); } catch (Throwable thrown) { error.set(thrown); }
        }).join();
        assertInstanceOf(IllegalStateException.class, error.get());
        assertTrue(slot.accept(pending, bridge));
        assertFalse(slot.isCurrent(first));
        assertTrue(slot.awaitConfirmation(pending));
        assertFalse(slot.isCurrent(pending));
    }

    @Test void damageWhileWaitingForAReplyDoesNotUndoExplicitHold() {
        for (Runnable hold : List.<Runnable>of(slot::stop, slot::waitHere)) {
            hold.run();
            var before = slot.outcome();
            var pending = slot.begin(UUID.randomUUID());
            slot.interrupt("damage");
            assertEquals(before, slot.outcome());
            assertFalse(slot.accept(pending, bridge));
            assertTrue(slot.accept(slot.begin(UUID.randomUUID()), bridge));
            slot.interrupt("damage");
            assertEquals(Outcome.State.CANCELLED, slot.outcome().state());
            assertTrue(slot.status().contains("damage"));
        }
    }

    @Test void stopInvalidatesEveryQueue() {
        var active = slot.begin(UUID.randomUUID());
        assertTrue(slot.accept(active, follow));
        var oldTicket = slot.begin(UUID.randomUUID());
        int[] actions = {0};
        Runnable oldPath = () -> slot.runIfCurrent(active, () -> actions[0]++);
        oldPath.run();
        assertEquals(1, actions[0]);
        assertTrue(slot.status().contains("follow") && slot.status().contains("pending"));
        slot.stop();
        slot.stop();
        assertFalse(slot.accept(oldTicket, bridge));
        actions[0] = 0;
        oldPath.run();
        assertEquals(0, actions[0]);
        assertEquals(Outcome.State.CANCELLED, slot.outcome().state());
        assertTrue(slot.pending().isEmpty());
        assertTrue(slot.plan().isEmpty());
        assertTrue(slot.begin(UUID.randomUUID()).revision() > oldTicket.revision() + 1);
    }

    @Test void previewCannotExecuteOrSurviveStopOrWait() {
        for (Runnable stop : List.<Runnable>of(slot::stop, slot::waitHere)) {
            var active = slot.begin(UUID.randomUUID());
            assertTrue(slot.accept(active, bridge));
            assertTrue(slot.awaitConfirmation(active));
            assertEquals(Outcome.State.AWAIT_CONFIRM, slot.outcome().state());
            slot.runIfCurrent(active, () -> fail("Ran before confirmation"));
            stop.run();
            assertTrue(slot.plan().isEmpty());
            assertFalse(slot.awaitConfirmation(active));
            slot.runIfCurrent(active, () -> fail("Resumed after stop"));
        }
        assertEquals(Outcome.State.IDLE, slot.outcome().state());
        assertTrue(slot.status().contains("waiting"));
    }

    @Test void replacementRejectsStaleAndDuplicateRequestsAndInterruptsConstruction() {
        var old = slot.begin(UUID.randomUUID());
        var newer = slot.begin(UUID.randomUUID());
        assertFalse(slot.accept(old, follow));
        assertFalse(slot.accept(newer, List.of()));
        assertFalse(slot.accept(newer, java.util.Collections.nCopies(4, bridge.getFirst())));
        var mutable = new ArrayList<>(bridge);
        assertTrue(slot.accept(newer, mutable));
        mutable.clear();
        assertEquals(bridge, slot.plan());
        assertFalse(slot.accept(newer, follow));
        slot.begin(UUID.randomUUID());
        slot.runIfCurrent(newer, () -> fail("Construction must pause immediately"));
        assertTrue(slot.plan().isEmpty());
    }

    @Test void sessionAndBotIsolationEvenForSameRequest() {
        var request = UUID.randomUUID();
        var first = slot.begin(request);
        var second = new TaskSlot(new BotId(UUID.randomUUID()), () -> {});
        var other = second.begin(request);
        var rejoined = new TaskSlot(id, () -> {});
        var fresh = rejoined.begin(request);
        assertFalse(rejoined.accept(first, follow));
        assertFalse(second.accept(first, follow));
        slot.stop();
        assertTrue(second.accept(other, follow));
        assertTrue(rejoined.accept(fresh, follow));
    }

    @Test void stopDuringReleaseWinsOverTheIncomingPlan() {
        // Releasing held items can call back into the server before accept returns.
        var callback = new AtomicReference<Runnable>();
        var current = new TaskSlot(id, () -> {
            var action = callback.getAndSet(null);
            if (action != null) action.run();
        });
        assertTrue(current.accept(current.begin(UUID.randomUUID()), follow));
        var replacement = current.begin(UUID.randomUUID());
        callback.set(current::stop);
        assertFalse(current.accept(replacement, bridge));
        assertTrue(current.plan().isEmpty());
        assertEquals(Outcome.State.CANCELLED, current.outcome().state());
    }

    @Test void stopDuringDiscardWinsOverTheIncomingRequest() {
        var previous = slot.begin(UUID.randomUUID());
        assertTrue(slot.onDiscard(previous, slot::stop));
        var replacement = slot.begin(UUID.randomUUID());
        assertTrue(slot.held());
        assertTrue(slot.pending().isEmpty());
        assertFalse(slot.accept(replacement, follow));
    }

    @Test void stopDuringAcceptanceCannotReviveTheReply() {
        var incoming = slot.begin(UUID.randomUUID());
        assertTrue(slot.onDiscard(incoming, slot::stop));
        assertFalse(slot.accept(incoming, bridge));
        assertTrue(slot.active().isEmpty() && slot.pending().isEmpty() && slot.held());
    }

    @Test void replacementDuringDiscardKeepsItsOwnTarget() {
        var old = slot.begin(UUID.randomUUID());
        var closed = new ArrayList<Ticket>();
        var nested = new AtomicReference<Ticket>();
        assertTrue(slot.trackTarget(old, () -> closed.add(old)));
        assertTrue(slot.onDiscard(old, () -> {
            var ticket = slot.begin(UUID.randomUUID());
            nested.set(ticket);
            assertTrue(slot.trackTarget(ticket, () -> closed.add(ticket)));
        }));
        var stale = slot.begin(UUID.randomUUID());
        assertEquals(List.of(old), closed);
        assertFalse(slot.accept(stale, follow));
        assertTrue(slot.accept(nested.get(), bridge));
        slot.stop();
        assertEquals(List.of(old, nested.get()), closed);
    }

    @Test void tentativeTargetCannotExecuteOrOutliveItsRequest() {
        var closed = new ArrayList<Ticket>();
        var original = slot.begin(UUID.randomUUID());
        var miss = slot.prepare(UUID.randomUUID());
        assertTrue(slot.trackTarget(miss, () -> closed.add(miss)));
        assertFalse(slot.trackTarget(miss, () -> fail("Resampled")));
        assertFalse(slot.accept(miss, bridge));
        assertFalse(slot.refuse(miss));
        assertFalse(slot.promote(miss, bridge));
        assertEquals(List.of(miss), closed);
        assertTrue(slot.accept(original, follow));
        var candidate = slot.prepare(UUID.randomUUID());
        assertTrue(slot.trackTarget(candidate, () -> closed.add(candidate)));
        assertTrue(slot.promote(candidate, bridge));
        assertFalse(slot.trackTarget(candidate, () -> fail("Re-aimed after admission")));
        var rejected = slot.prepare(UUID.randomUUID());
        assertTrue(slot.refuse(rejected));
        assertFalse(slot.accept(candidate, bridge));
        assertTrue(slot.isCurrent(original));
        assertEquals(List.of(miss, candidate), closed);
    }

    @Test void stopDuringTeamWithdrawalInvalidatesTheSampleBeforePromotion() {
        var onRelease = new AtomicReference<Runnable>();
        var worker = new TaskSlot(id, () -> {
            var action = onRelease.getAndSet(null);
            if (action != null) action.run();
        });
        var old = worker.begin(UUID.randomUUID());
        assertTrue(worker.accept(old, bridge));
        var candidate = worker.prepare(UUID.randomUUID());
        var closed = new ArrayList<Ticket>();
        assertTrue(worker.trackTarget(candidate, () -> closed.add(candidate)));
        onRelease.set(worker::stop);
        assertTrue(worker.withdrawEffects(candidate));
        assertFalse(worker.promote(candidate, List.of(new Step("mine_iron", "pointed", 1))));
        assertTrue(worker.held() && worker.active().isEmpty() && worker.pending().isEmpty());
        assertEquals(List.of(candidate), closed);
    }

    @Test void completedStepRevokesOldInputButFailureDiscardsTheTail() {
        var first = slot.begin(UUID.randomUUID());
        var back = new Step("return_to_owner", "owner", 0);
        var give = new Step("deliver", "owner", 0);
        assertTrue(slot.accept(first, List.of(new Step("mine_iron", "pointed", 3), back, give)));
        assertTrue(slot.progress(first, 3));
        assertTrue(slot.finish(first, Outcome.State.DONE, "mined"));
        assertEquals(List.of(back, give), slot.plan());
        assertEquals(0, slot.outcome().completed());
        assertFalse(slot.finish(first, Outcome.State.DONE, "stale"));
        slot.runIfCurrent(first, () -> fail("Old action ran during return"));
        var returning = slot.active().orElseThrow();
        assertEquals(first.requestId(), returning.requestId());
        assertTrue(slot.finish(returning, Outcome.State.BLOCKED, "wall"));
        assertTrue(slot.plan().isEmpty());
        assertTrue(slot.active().isEmpty());
        assertEquals("wall", slot.status());
    }

    @Test void stopInsideStepReleaseCancelsTheRemainingPlan() {
        var onRelease = new AtomicReference<Runnable>();
        var current = new TaskSlot(id, () -> {
            var action = onRelease.getAndSet(null);
            if (action != null) action.run();
        });
        var ticket = current.begin(UUID.randomUUID());
        assertTrue(current.accept(ticket, List.of(new Step("return_to_owner", "owner", 0),
                new Step("deliver", "owner", 0))));
        onRelease.set(current::stop);
        current.finish(ticket, Outcome.State.DONE, "arrived");
        assertTrue(current.plan().isEmpty());
        assertTrue(current.active().isEmpty());
        assertEquals(Outcome.State.CANCELLED, current.outcome().state());
    }
}
