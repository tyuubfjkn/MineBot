package dev.minebot.metrics;

import static dev.minebot.metrics.RunStats.Result.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.minebot.bot.BotId;
import dev.minebot.survival.Needs;
import dev.minebot.task.Outcome.State;
import dev.minebot.task.Step;
import dev.minebot.task.TaskSlot;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RunStatsTest {
    private long nanos;

    @Test void integerPercentilesUseNearestRankForLiveAndSnapshotSamples() {
        for (int size : List.of(100, 25, 75, 200, 400, 500, 16_384, 12_000, 12_001, 16_383, 9_999, 1, 2)) {
            var stats = new RunStats();
            for (int i = size; i > 0; i--) stats.record(i);
            var samples = stats.snapshot().tickNanos();
            var original = samples.values();
            for (int p = 1; p <= 100; p++) {
                int rank = (p * size + 99) / 100;
                String at = "P" + p + " of " + size;
                assertEquals(rank, stats.percentile(p / 100.0), at);
                assertEquals(rank, samples.percentile(p / 100.0), at);
            }
            assertArrayEquals(original, samples.values());
        }
    }

    @Test void percentileDistinguishesAdjacentFractionsAtDecimalBoundaries() {
        var stats = new RunStats();
        for (int i = 1; i <= 100; i++) stats.record(i);
        assertEquals(1, stats.percentile(Double.MIN_VALUE));
        assertEquals(7, stats.percentile(Math.nextDown(0.07)));
        assertEquals(7, stats.percentile(0.07));
        assertEquals(8, stats.percentile(Math.nextUp(0.07)));
        assertEquals(36, stats.percentile(Math.nextUp(0.35)));
    }

    @Test void countSlowAndFailed() {
        var stats = new RunStats();
        for (long i = 1; i <= 100; i++) stats.record(i);
        assertEquals(95L, stats.percentile(0.95));
        for (var result : List.of(SUCCESS, FAILED, CANCELLED, TIMEOUT)) stats.order().finish(result);
        var counts = stats.snapshot().orders();
        assertEquals(4, counts.attempts());
        assertEquals(2, counts.failures());
        assertEquals(1, counts.timeouts());
        assertEquals(1, counts.cancellations());
        assertEquals(0, counts.pending());
        assertEquals(counts.attempts(), counts.successes() + counts.failures() + counts.cancellations());
        assertEquals(0, stats.snapshot().firstActionNanos().total());
    }

    @Test void boundedChronologicalWindowPreservesOutliersAndSnapshots() {
        var stats = new RunStats();
        assertThrows(IllegalStateException.class, () -> stats.percentile(0.5));
        assertThrows(IllegalArgumentException.class, () -> stats.record(-1));
        for (long n : List.of(7L, 2L, 4L, 0L, 9L)) stats.record(n);
        var before = stats.snapshot().tickNanos();
        assertEquals(4, before.percentile(0.5));
        assertEquals(7, before.percentile(0.61));
        assertEquals(0, before.percentile(0.01));
        for (double bad : List.of(0.0, -0.1, Math.nextUp(1.0), Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY))
            assertThrows(IllegalArgumentException.class, () -> stats.percentile(bad));
        for (int i = 0; i < 16384; i++) stats.record(1);
        stats.record(800_000_000L);
        var after = stats.snapshot().tickNanos();
        assertEquals(16390, after.total());
        assertEquals(16384, after.values().length);
        assertEquals(800_000_000L, after.values()[16383]);
        after.values()[16383] = 1;
        assertEquals(800_000_000L, after.percentile(1));
        assertEquals(1, stats.percentile(0.95));
        assertArrayEquals(new long[] {7, 2, 4, 0, 9}, before.values());
    }

    @Test void oneReceiptSpansDelayedReplyStaleInputsAndSeveralSteps() {
        var stats = new RunStats(() -> nanos);
        var slot = new TaskSlot(new BotId(UUID.randomUUID()), () -> {}, t -> {}, stats);
        var t = stats.command(() -> {
            nanos = 5;
            return slot.begin(UUID.randomUUID());
        });
        nanos = 20_000_000_000L;
        slot.modelReturned(t);
        assertTrue(slot.accept(t, List.of(new Step("mine_iron", "pointed", 1), new Step("return", "owner", 0))));
        nanos += 10;
        slot.action(t);
        nanos += 50;
        assertTrue(slot.finish(t, State.DONE, "mined"));
        assertEquals(1, stats.snapshot().orders().pending());
        slot.action(slot.active().orElseThrow());
        nanos += 40;
        assertTrue(slot.finish(slot.active().orElseThrow(), State.DONE, "arrived"));
        var rejected = slot.begin(UUID.randomUUID());
        slot.action(t);
        slot.reject(rejected);
        slot.stop();
        var s = stats.snapshot();
        assertEquals(1, s.commands());
        assertEquals(2, s.orders().attempts());
        assertEquals(1, s.orders().successes());
        assertEquals(1, s.orders().failures());
        assertArrayEquals(new long[]{20_000_000_000L}, s.modelNanos().values());
        assertArrayEquals(new long[]{20_000_000_010L}, s.firstActionNanos().values());
        assertArrayEquals(new long[]{20_000_000_100L, 0}, s.endNanos().values());
        assertEquals(new RunStats.Timeline(0L, 20_000_000_000L, 20_000_000_010L, 20_000_000_100L,
                SUCCESS), s.recent().getFirst());
        assertNull(s.recent().getLast().firstAction());
        assertNull(s.recent().getLast().modelReturned());
    }

    @Test void previewTimeoutAfterResupplySettlesOnceWithoutAFirstInput() {
        var stats = new RunStats(() -> nanos);
        var owner = UUID.randomUUID();
        var slot = new TaskSlot(new BotId(UUID.randomUUID()), () -> {}, t -> {}, stats);
        var original = slot.begin(UUID.randomUUID());
        assertTrue(slot.accept(original, List.of(new Step("bridge", "pointed", 3))));
        assertTrue(slot.pauseForSupplies(original, owner, 0,
                n -> Needs.bridge(n, nanos == 0 ? 1 : 3), () -> true));
        nanos = 20;
        assertTrue(slot.pause().orElseThrow().resume(owner, original));
        var latest = slot.active().orElseThrow();
        slot.timeout(original, "stale");
        assertEquals(1, stats.snapshot().orders().pending());
        nanos = 30_000_000_020L;
        slot.timeout(latest, "expired");
        slot.stop();
        var s = stats.snapshot();
        assertEquals(1, s.orders().attempts());
        assertEquals(1, s.orders().failures());
        assertEquals(1, s.orders().timeouts());
        assertEquals(0, s.orders().cancellations());
        assertEquals(0, s.firstActionNanos().total());
        assertArrayEquals(new long[]{30_000_000_020L}, s.endNanos().values());
    }

    @Test void boundedOrderHistoryLeavesLifetimeTotalsIntact() {
        var stats = new RunStats(() -> nanos);
        for (nanos = 0; nanos < 260; nanos++) stats.order().finish(CANCELLED);
        var s = stats.snapshot();
        assertEquals(260, s.orders().cancellations());
        assertEquals(256, s.recent().size());
        assertEquals(4L, s.recent().getFirst().received());
        assertEquals(259L, s.recent().getLast().ended());
    }
}
