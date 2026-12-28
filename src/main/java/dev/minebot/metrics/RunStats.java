package dev.minebot.metrics;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** One server lifetime. Only transport methods are called by workers. Snapshot on the server thread. */
public final class RunStats {
    public enum Result { SUCCESS, FAILED, TIMEOUT, CLARIFY, CANCELLED }
    public record Counts(long attempts, long successes, long failures, long cancellations,
                         long timeouts, long clarifications, long pending) {}
    /** Monotonic nanoseconds relative to this run. A missing event has no timestamp. */
    public record Timeline(long received, Long modelReturned, Long firstAction, long ended, Result result) {}
    public record Snapshot(long commands, Counts orders, Counts requests, Counts transports, long queued,
                           Samples tickNanos, Samples runnerNanos, Samples pathBacklog,
                           Samples modelNanos, Samples firstActionNanos, Samples endNanos, List<Timeline> recent) {}

    /** Chronological copy. An empty series has no latency, distinct from a measured zero. */
    public static final class Samples {
        private final long total;
        private final long[] values;

        private Samples(long total, long[] values) {
            this.total = total;
            this.values = values;
        }

        public long total() { return total; }
        public long[] values() { return values.clone(); }

        public long percentile(double fraction) {
            if (!(fraction > 0 && fraction <= 1)) throw new IllegalArgumentException("Expected 0 < p <= 1");
            if (values.length == 0) throw new IllegalStateException("No samples");
            var sorted = values();
            Arrays.sort(sorted);
            // Use the round-trippable decimal fraction so P7 of 100 stays at rank 7.
            int rank = BigDecimal.valueOf(fraction).multiply(BigDecimal.valueOf(sorted.length))
                    .setScale(0, RoundingMode.CEILING).intValueExact();
            return sorted[rank - 1];
        }
    }

    private static final class Window {
        private static final int LIMIT = 16_384;
        private long[] values;
        private long total;

        void add(long value) {
            if (value < 0) throw new IllegalArgumentException("Negative sample");
            if (values == null) values = new long[LIMIT];
            values[(int) (total++ % LIMIT)] = value;
        }

        Samples copy() {
            if (total < LIMIT) return new Samples(total, total == 0 ? new long[0] : Arrays.copyOf(values, (int) total));
            int start = (int) (total % LIMIT);
            long[] copy = new long[LIMIT];
            System.arraycopy(values, start, copy, 0, LIMIT - start);
            System.arraycopy(values, 0, copy, LIMIT - start, start);
            return new Samples(total, copy);
        }
    }

    private static final class Counter {
        private long attempts, successes, failures, cancellations, timeouts, clarifications;

        void finish(Result result) {
            switch (result) {
                case SUCCESS -> successes++;
                case CANCELLED -> cancellations++;
                case FAILED, TIMEOUT, CLARIFY -> {
                    failures++;
                    if (result == Result.TIMEOUT) timeouts++;
                    if (result == Result.CLARIFY) clarifications++;
                }
            }
        }

        Counts copy() {
            return new Counts(attempts, successes, failures, cancellations, timeouts, clarifications,
                    attempts - successes - failures - cancellations);
        }
    }

    private final LongSupplier nanos;
    private final long origin;
    private final ArrayDeque<Timeline> recent = new ArrayDeque<>();
    private final Counter orders = new Counter(), requests = new Counter(), transports = new Counter();
    private final Window ticks = new Window(), runners = new Window(), paths = new Window();
    private final Window model = new Window(), first = new Window(), end = new Window();
    private long commands, queued;
    private Long receipt;

    public RunStats() { this(System::nanoTime); }
    RunStats(LongSupplier nanos) {
        this.nanos = nanos;
        this.origin = nanos.getAsLong();
    }

    private long now() { return nanos.getAsLong() - origin; }

    public void record(long tickNanos) { ticks.add(tickNanos); }
    public long percentile(double fraction) { return ticks.copy().percentile(fraction); }
    public void runner(long nanos) { runners.add(nanos); }
    public void backlog(int unfinished) { paths.add(unfinished); }

    /** Synchronous routing may issue several orders. All start at the same command receipt. */
    public <T> T command(Supplier<T> route) {
        var previous = receipt;
        receipt = now();
        commands++;
        try {
            return route.get();
        } finally {
            receipt = previous;
        }
    }

    /** Owned by the slot through step changes and supply pauses. No external identifiers. */
    public final class Order {
        private final long received = receipt != null ? receipt : now();
        private Long returned, action;
        private boolean ended;
        private Order() { orders.attempts++; }

        public void modelReturned() {
            if (returned != null || ended) return;
            returned = now();
            model.add(returned - received);
        }
        public void action() {
            if (action != null || ended) return;
            action = now();
            first.add(action - received);
        }
        public void finish(Result result) {
            if (ended) return;
            ended = true;
            long finished = now();
            end.add(finished - received);
            orders.finish(result);
            if (recent.size() == 256) recent.removeFirst();
            recent.addLast(new Timeline(received, returned, action, finished, result));
        }
    }

    public Order order() { return new Order(); }
    /** First model response of a talk, independent of subsequent Runner orders or periodic check-ins. */
    public void modelLatency(long nanos) { model.add(nanos); }
    public void requestStarted() { requests.attempts++; }
    public void requestEnded(Result result) { requests.finish(result); }

    // Keep worker critical sections independent of HTTP, game objects and sample copies.
    public synchronized void enqueue() { queued++; }
    public synchronized void dequeue(boolean sent) {
        queued--;
        if (sent) transports.attempts++;
    }
    public synchronized void transportEnded(Result result) { transports.finish(result); }

    public Snapshot snapshot() {
        Counts http;
        long waiting;
        synchronized (this) {
            http = transports.copy();
            waiting = queued;
        }
        return new Snapshot(commands, orders.copy(), requests.copy(), http, waiting, ticks.copy(), runners.copy(),
                paths.copy(), model.copy(), first.copy(), end.copy(), List.copyOf(recent));
    }
}
