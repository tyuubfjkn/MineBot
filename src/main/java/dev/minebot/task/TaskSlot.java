package dev.minebot.task;

import dev.minebot.bot.BotId;
import dev.minebot.survival.LawPolicy;
import dev.minebot.task.Outcome.State;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/** One online lifetime. Call only on its server thread, including when applying worker results. */
public final class TaskSlot {
    private static final AtomicLong SESSIONS = new AtomicLong();
    private final Thread thread = Thread.currentThread();
    private final BotId bot;
    private final Runnable release;
    private final long session = SESSIONS.incrementAndGet();
    private long revision;
    private Ticket pending;
    private Ticket executing;
    private List<Step> plan = List.of();
    private Outcome outcome = new Outcome(State.IDLE, "idle", 0);
    private boolean explicitHold;
    private boolean closed;

    public TaskSlot(BotId bot, Runnable release) {
        this.bot = Objects.requireNonNull(bot);
        this.release = Objects.requireNonNull(release);
    }

    private void requireThread() {
        if (Thread.currentThread() != thread) throw new IllegalStateException("Server thread required");
    }

    /** Only a standalone follow can continue while an action request is being resolved. */
    public Ticket begin(UUID requestId) {
        requireThread();
        if (closed) throw new IllegalStateException("Session ended");
        Objects.requireNonNull(requestId);
        var ticket = new Ticket(bot, session, ++revision, requestId);
        pending = ticket;
        if (executing != null && !(outcome.state() == State.RUNNING && plan.size() == 1
                && "follow".equals(plan.getFirst().action()))) retirePlan(State.CANCELLED, "interrupted");
        return ticket;
    }

    /** Caller validates skills and targets before handing over a plan. Consume the ticket only once. */
    public boolean accept(Ticket ticket, List<Step> steps) {
        requireThread();
        if (pending == null || !pending.equals(ticket) || steps == null || steps.isEmpty() || steps.size() > 3)
            return false;
        if (!steps.stream().allMatch(LawPolicy::order)) {
            pending = null;
            return false;
        }
        var accepted = List.copyOf(steps);
        if (executing != null) {
            retirePlan(State.CANCELLED, "replaced");
            // Releasing inputs can invoke game callbacks, including a reentrant stop.
            if (!ticket.equals(pending)) return false;
        }
        pending = null;
        executing = ticket;
        explicitHold = false;
        plan = accepted;
        outcome = new Outcome(State.RUNNING, plan.getFirst().action(), 0);
        return true;
    }

    /** Recheck when a deferred path or input would actually take effect. */
    public boolean isCurrent(Ticket ticket) {
        requireThread();
        return outcome.state() == State.RUNNING && executing.equals(ticket);
    }

    public void runIfCurrent(Ticket ticket, Runnable input) {
        if (isCurrent(ticket)) input.run();
    }

    public boolean awaitConfirmation(Ticket ticket) {
        requireThread();
        if (!isCurrent(ticket)) return false;
        outcome = new Outcome(State.AWAIT_CONFIRM, "awaiting confirmation", 0);
        release.run();
        return ticket.equals(executing);
    }

    public void stop() { hold(State.CANCELLED, "stopped"); }

    public void waitHere() { hold(State.IDLE, "waiting"); }

    private void hold(State state, String reason) {
        requireThread();
        explicitHold = true;
        cancel(state, reason, false);
    }

    public void interrupt(String reason) {
        requireThread();
        // A pending request alone has not superseded the owner's stop/wait.
        if (explicitHold) cancel(outcome.state(), outcome.reason(), false);
        else cancel(State.CANCELLED, "stopped, " + reason, false);
    }

    public void close() { cancel(State.CANCELLED, "session ended", true); }

    /** Revoke every ticket across a level change, retaining only an explicit owner's hold. */
    public TaskSlot transition(String reason) {
        requireThread();
        if (closed) throw new IllegalStateException("Session ended");
        var next = new TaskSlot(bot, release);
        next.explicitHold = explicitHold;
        next.outcome = explicitHold ? outcome : new Outcome(State.CANCELLED, "stopped, " + reason, 0);
        close();
        return next;
    }

    /** Stop conflicting input or a preview, without discarding an unrelated request being resolved. */
    public void yieldToPlayer() {
        requireThread();
        if (executing != null) retirePlan(State.CANCELLED, "stopped to give way");
    }

    private void cancel(State state, String reason, boolean endSession) {
        requireThread();
        if (closed) return;
        closed = endSession;
        ++revision;
        pending = null;
        retirePlan(state, reason);
    }

    private void retirePlan(State state, String reason) {
        executing = null;
        plan = List.of();
        outcome = new Outcome(state, reason, 0);
        release.run();
    }

    public Optional<Ticket> pending() { requireThread(); return Optional.ofNullable(pending); }
    public boolean held() { requireThread(); return explicitHold || closed; }
    public List<Step> plan() { requireThread(); return plan; }
    public Outcome outcome() { requireThread(); return outcome; }

    public String status() {
        requireThread();
        String action = outcome.state() == State.RUNNING ? "running " + outcome.reason() : outcome.reason();
        return action + (pending == null ? "" : ", request pending");
    }
}
