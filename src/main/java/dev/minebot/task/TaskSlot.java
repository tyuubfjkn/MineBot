package dev.minebot.task;

import dev.minebot.bot.BotId;
import dev.minebot.metrics.RunStats;
import dev.minebot.metrics.RunStats.Result;
import dev.minebot.survival.LawPolicy;
import dev.minebot.survival.Needs.Kind;
import dev.minebot.task.Outcome.State;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/** One online lifetime. Call only on its server thread, including when applying worker results. */
public final class TaskSlot {
    private static final AtomicLong SESSIONS = new AtomicLong();
    private final Thread thread = Thread.currentThread();
    private final BotId bot;
    private final Runnable release;
    private final Consumer<Ticket> relinquish;
    private final RunStats stats;
    private RunStats.Order pendingOrder, runningOrder;
    private final long session = SESSIONS.incrementAndGet();
    // Candidate allocation must never invalidate a pending model reply if validation later fails.
    private long revision;
    private long ticketNumber;
    private long lastRevokedFollow;
    private long sampleNumber;
    private Receipts receipts = new Receipts(null, 0, 0, 0);

    /** Only verified, cumulative effects. A plan replacement within one logical run keeps its totals. */
    record Receipts(UUID run, int broken, int placed, int delivered) {
        Receipts add(String action, int count) {
            return switch (action) {
                case "mine_iron" -> new Receipts(run, broken + count, placed, delivered);
                case "bridge" -> new Receipts(run, broken, placed + count, delivered);
                case "deliver" -> new Receipts(run, broken, placed, delivered + count);
                default -> this;
            };
        }
    }

    Receipts receipts() { requireThread(); return receipts; }
    long version() { requireThread(); return revision; }

    /** A sensing key can never equal a positive candidate, pending or executing ticket. */
    Ticket sample(UUID run) {
        requireThread();
        if (closed) throw new IllegalStateException("Session ended");
        return new Ticket(bot, session, --sampleNumber, Objects.requireNonNull(run));
    }

    void abandon(Ticket ticket) {
        requireThread();
        if (ticket.equals(candidate)) clearCandidate();
    }

    private Ticket candidate;
    private Ticket pending;
    private boolean pendingEffects;
    private boolean pendingWork;
    private boolean pendingDirect;
    private Runnable onDiscard;
    private String requestFailure = "";
    private Ticket executing;
    private record Target(Ticket origin, Runnable cleanup) {}
    private Target candidateTarget;
    private Target pendingTarget;
    private Target executingTarget;
    private SupplyPause pause;
    private List<Step> plan = List.of();
    private Outcome outcome = new Outcome(State.IDLE, "idle", 0);
    private boolean explicitHold;
    private boolean directFollow;
    private boolean followPending;
    private boolean closed;

    public TaskSlot(BotId bot, Runnable release) {
        this(bot, release, ticket -> {});
    }

    public TaskSlot(BotId bot, Runnable release, Consumer<Ticket> relinquish) {
        this(bot, release, relinquish, new RunStats());
    }

    public TaskSlot(BotId bot, Runnable release, Consumer<Ticket> relinquish, RunStats stats) {
        this.stats = Objects.requireNonNull(stats);
        this.relinquish = Objects.requireNonNull(relinquish);
        this.bot = Objects.requireNonNull(bot);
        this.release = Objects.requireNonNull(release);
    }

    private void requireThread() {
        if (Thread.currentThread() != thread) throw new IllegalStateException("Server thread required");
    }

    public Ticket begin(UUID requestId) {
        var ticket = prepare(requestId);
        promote(ticket, List.of());
        return ticket;
    }

    /** Reserve a unique identity for the original sample, without starting or replacing any order. */
    Ticket prepare(UUID requestId) {
        requireThread();
        if (closed) throw new IllegalStateException("Session ended");
        Objects.requireNonNull(requestId);
        clearCandidate();
        candidate = new Ticket(bot, session, ++ticketNumber, requestId);
        return candidate;
    }

    private void clearCandidate() {
        candidate = null;
        var old = candidateTarget;
        candidateTarget = null;
        if (old != null) old.cleanup.run();
    }

    /** Only a standalone follow can continue while an admitted action request is being resolved. */
    boolean promote(Ticket ticket, List<Step> steps) {
        return promote(ticket, steps, false);
    }

    boolean promote(Ticket ticket, List<Step> steps, boolean fixed) {
        requireThread();
        if (!ticket.equals(candidate)) return false;
        discardPending();
        if (!ticket.equals(candidate)) return false; // onDiscard may have stopped or superseded us.
        candidate = null;
        pendingTarget = candidateTarget;
        candidateTarget = null;
        pending = ticket;
        pendingDirect = fixed;
        followPending = false;
        ++revision;
        pendingEffects = hasEffects(steps);
        pendingWork = steps.isEmpty() || hasWork(steps); // begin() has no allowlist yet.
        pendingOrder = stats.order();
        if (executing != null && !(outcome.state() == State.RUNNING && plan.size() == 1
                && "follow".equals(plan.getFirst().action()))) retirePlan(State.CANCELLED, "interrupted");
        return ticket.equals(pending);
    }

    /** Invalidate even a later construction step, without stopping an independent walk or handoff. */
    public void revokeWork() {
        requireThread();
        clearCandidate();
        if (pendingWork || pendingTarget != null) discardPending();
        if (hasWork(plan)) retirePlan(State.CANCELLED, "work area closed");
    }

    /** Retain unrelated work, but a late plan cannot revive an earlier permission to follow. */
    public void revokeFollow() {
        requireThread();
        lastRevokedFollow = ticketNumber;
        followPending = false;
        if (plan.stream().anyMatch(s -> "follow".equals(s.action()) || "retreat".equals(s.action())))
            retirePlan(State.CANCELLED, "owner left survival");
    }

    private boolean staleFollow(Ticket ticket, List<Step> steps) {
        return ticket.revision() <= lastRevokedFollow && steps.stream().anyMatch(s -> "follow".equals(s.action()));
    }

    private static boolean hasEffects(List<Step> steps) {
        return hasWork(steps) || steps.stream().anyMatch(step -> "deliver".equals(step.action()));
    }

    private static boolean hasWork(List<Step> steps) {
        return steps.stream().anyMatch(step -> switch (step.action()) {
            case "mine_iron", "bridge", "bridge_preview" -> true;
            default -> false;
        });
    }

    /** Refusal of an authorized action still withdraws permission for hazardous work, including tails. */
    boolean refuse(Ticket ticket) {
        return withdrawEffects(ticket, true);
    }

    /** Release the previous order's sites before a team tries to claim its newly sampled shares. */
    boolean withdrawEffects(Ticket ticket) {
        return withdrawEffects(ticket, false);
    }

    private boolean withdrawEffects(Ticket ticket, boolean discardCandidate) {
        requireThread();
        if (!ticket.equals(candidate)) return false;
        boolean stopPending = pendingEffects || pendingTarget != null;
        boolean stopActive = hasEffects(plan);
        if (stopPending) discardPending();
        if (!ticket.equals(candidate)) return stopPending;
        if (discardCandidate) clearCandidate();
        if (stopActive) retirePlan(State.CANCELLED, "stopped after a change of orders");
        return stopPending || stopActive;
    }

    /** At most one issuance sample per request. Its lifetime spans supply pauses and ticket rotation. */
    public boolean trackTarget(Ticket ticket, Runnable cleanup) {
        requireThread();
        if (candidate != null && candidate.equals(ticket) && candidateTarget == null) {
            candidateTarget = new Target(ticket, Objects.requireNonNull(cleanup));
            return true;
        }
        if (pending == null || !pending.equals(ticket) || pendingTarget != null) return false;
        pendingTarget = new Target(ticket, Objects.requireNonNull(cleanup));
        return true;
    }

    public boolean executingTarget(Ticket origin) {
        requireThread();
        return executingTarget != null && executingTarget.origin.equals(origin);
    }

    /** Revoke transport ownership immediately, even on replacement in the same game tick. */
    public boolean onDiscard(Ticket ticket, Runnable action) {
        requireThread();
        if (pending == null || !pending.equals(ticket) || onDiscard != null) return false;
        onDiscard = Objects.requireNonNull(action);
        return true;
    }

    private Runnable clearRequest() {
        pending = null;
        pendingEffects = false;
        pendingWork = false;
        pendingDirect = false;
        requestFailure = "";
        var action = onDiscard;
        onDiscard = null;
        return action;
    }

    private void discardPending() {
        discardPending(Result.CANCELLED);
    }

    private void discardPending(Result result) {
        if (pendingOrder != null) pendingOrder.finish(result);
        pendingOrder = null;
        var action = clearRequest();
        var old = pendingTarget;
        pendingTarget = null;
        if (old != null) old.cleanup.run();
        if (action != null) action.run();
    }

    public void reject(Ticket ticket) {
        reject(ticket, "");
    }

    public void reject(Ticket ticket, String reason) {
        reject(ticket, reason, Result.FAILED);
    }

    public void reject(Ticket ticket, String reason, Result result) {
        requireThread();
        if (pending != null && pending.equals(ticket)) {
            discardPending(result);
            requestFailure = reason;
        }
    }

    public void modelReturned(Ticket ticket) {
        requireThread();
        if (pending != null && pending.equals(ticket)) pendingOrder.modelReturned();
    }

    public void action(Ticket ticket) {
        if (isCurrent(ticket)) runningOrder.action();
    }

    public String requestFailure() { requireThread(); return requestFailure; }

    /** Caller validates skills and targets before handing over a plan. Consume the ticket only once. */
    public boolean accept(Ticket ticket, List<Step> steps) {
        requireThread();
        if (pending == null || !pending.equals(ticket) || steps == null || steps.isEmpty() || steps.size() > 3)
            return false;
        if (!steps.stream().allMatch(LawPolicy::order) || staleFollow(ticket, steps)) {
            discardPending(Result.FAILED);
            return false;
        }
        var accepted = List.copyOf(steps);
        if (executing != null) {
            retirePlan(State.CANCELLED, "replaced");
            // Releasing inputs can invoke game callbacks, including a reentrant stop.
            if (!ticket.equals(pending)) return false;
            if (staleFollow(ticket, accepted)) {
                discardPending(Result.CANCELLED);
                return false;
            }
        }
        runningOrder = pendingOrder;
        pendingOrder = null;
        directFollow = pendingDirect && accepted.size() == 1 && accepted.getFirst().action().equals("follow");
        var action = clearRequest();
        executing = ticket;
        if (!ticket.requestId().equals(receipts.run())) receipts = new Receipts(ticket.requestId(), 0, 0, 0);
        executingTarget = pendingTarget;
        pendingTarget = null;
        explicitHold = false;
        plan = accepted;
        outcome = new Outcome(State.RUNNING, plan.getFirst().action(), 0);
        if (action != null) action.run();
        return isCurrent(ticket);
    }

    /** Recheck when a deferred path or input would actually take effect. */
    public boolean isCurrent(Ticket ticket) {
        requireThread();
        return outcome.state() == State.RUNNING && executing.equals(ticket);
    }

    public void runIfCurrent(Ticket ticket, Runnable input) {
        if (isCurrent(ticket)) input.run();
    }

    public boolean progress(Ticket ticket, int completed) {
        if (!isCurrent(ticket) || completed < outcome.completed() || completed > plan.getFirst().count()) return false;
        receipts = receipts.add(plan.getFirst().action(), completed - outcome.completed());
        outcome = new Outcome(State.RUNNING, outcome.reason(), completed);
        return true;
    }

    public boolean awaitConfirmation(Ticket ticket) {
        requireThread();
        if (!isCurrent(ticket)) return false;
        outcome = new Outcome(State.AWAIT_CONFIRM, "awaiting confirmation", outcome.completed());
        release.run();
        return ticket.equals(executing);
    }

    /** Consume the waiting state once, only after the preview and site have been rechecked. */
    public boolean confirmBridge(Ticket ticket) {
        requireThread();
        if (outcome.state() != State.AWAIT_CONFIRM || !executing.equals(ticket)
                || !plan.getFirst().action().equals("bridge")) return false;
        outcome = new Outcome(State.RUNNING, "bridge", outcome.completed());
        return true;
    }

    /** A skill supplies confirmed progress and a live check pinned to its original target. */
    public boolean pauseForSupplies(Ticket ticket, UUID owner, int completed,
                                    IntFunction<Map<Kind, Integer>> inventory, BooleanSupplier valid) {
        return pauseWithReason(ticket, owner, completed, inventory,
                () -> valid.getAsBoolean() ? null : "the original task is no longer safe or valid");
    }

    /** A non-null failure captures the cause and verified progress before release discards the skill. */
    public boolean pauseWithReason(Ticket ticket, UUID owner, int completed,
                                   IntFunction<Map<Kind, Integer>> inventory, Supplier<String> invalidation) {
        return pauseWithReason(ticket, owner, completed, inventory, invalidation, reason -> {});
    }

    /** Report only a cancellation observed by this first check, never a failed or superseded request. */
    public boolean pauseWithReason(Ticket ticket, UUID owner, int completed,
                                   IntFunction<Map<Kind, Integer>> inventory, Supplier<String> invalidation,
                                   Consumer<String> onCancellation) {
        if (!isCurrent(ticket) || owner == null || pending != null || completed < outcome.completed()) return false;
        var step = plan.getFirst();
        if (!List.of("mine_iron", "bridge", "deliver").contains(step.action()) || completed >= step.count())
            return false;
        int left = step.count() - completed;
        if (inventory.apply(left).isEmpty() || !isCurrent(ticket)) return false;
        relinquish.accept(ticket);
        if (!isCurrent(ticket)) return false;
        var created = new SupplyPause(this, owner, ticket, left, inventory, Objects.requireNonNull(invalidation));
        pause = created;
        outcome = new Outcome(State.BLOCKED, "MISSING_SUPPLIES", completed);
        release.run();
        if (pause != created || !ticket.equals(executing)) return false;
        if (created.recheck()) return true;
        if (created.cancellation() != null) onCancellation.accept(created.cancellation());
        return false;
    }

    /** An interrupt advances the revision once. A stop or new order during release advances it again. */
    boolean interruptPause(SupplyPause expected, String reason) {
        requireThread();
        if (pause != expected || pause == null) return false;
        long before = revision;
        interrupt(reason);
        return revision == before + 1;
    }

    boolean resume(SupplyPause expected) {
        requireThread();
        if (pause != expected || pause == null) return false;
        pause = null;
        // Deferred input from before the pause must never become current again.
        ++revision;
        executing = new Ticket(bot, session, ++ticketNumber, executing.requestId());
        var action = plan.getFirst().action();
        outcome = action.equals("bridge")
                ? new Outcome(State.AWAIT_CONFIRM, "awaiting confirmation", outcome.completed())
                : new Outcome(State.RUNNING, action, outcome.completed());
        return true;
    }

    public Optional<SupplyPause> pause() { requireThread(); return Optional.ofNullable(pause); }
    public Optional<Ticket> active() { requireThread(); return Optional.ofNullable(executing); }

    /** An interrupted conversation cannot cancel a replacement, including a separately pending order. */
    void cancelOrder(Ticket ticket, String reason) {
        requireThread();
        if (ticket.equals(executing)) retirePlan(State.CANCELLED, reason);
    }

    public void stop() { hold(State.CANCELLED, "stopped"); }

    public void waitHere() { hold(State.IDLE, "waiting"); }

    /** Bind a handoff to the verified pickup balance when its turn comes. */
    void deliveryAmount(Ticket ticket, int count) {
        if (!isCurrent(ticket) || !plan.getFirst().equals(new Step("deliver", "owner", 0)) || count < 1)
            throw new IllegalArgumentException("Invalid delivery.");
        var bound = new ArrayList<>(plan);
        bound.set(0, new Step("deliver", "owner", count));
        plan = List.copyOf(bound);
    }

    /** End only the running task. A separate request still being resolved retains its ticket. */
    public boolean finish(Ticket ticket, State state, String reason) {
        if (!isCurrent(ticket) || state != State.DONE && state != State.BLOCKED && state != State.FAILED)
            return false;
        if (state == State.DONE && plan.size() > 1) {
            // Invalidate every delayed input before releasing the previous step. A stop in
            // the release callback must also retire the tail. Only the next tick may start it.
            relinquish.accept(ticket);
            plan = plan.subList(1, plan.size());
            ++revision;
            executing = new Ticket(bot, session, ++ticketNumber, ticket.requestId());
            outcome = new Outcome(State.RUNNING, plan.getFirst().action(), 0);
            release.run();
        } else retirePlan(state, reason);
        return true;
    }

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

    /** Preserve interruption semantics while recording the expired order as a failure. */
    public void timeout(Ticket ticket, String reason) {
        requireThread();
        if (executing == null || !executing.equals(ticket)) return;
        runningOrder.finish(Result.TIMEOUT);
        interrupt(reason);
    }

    public void close() { cancel(State.CANCELLED, "session ended", true); }

    /** Revoke every ticket across a level change, retaining only an explicit owner's hold. */
    public TaskSlot transition(String reason) {
        return transition(reason, false);
    }

    /** A pending conversation may coexist with direct follow. Neither AI plans nor their tails qualify. */
    public boolean continuousFollow() {
        requireThread();
        return directFollow && outcome.state() == State.RUNNING;
    }

    public boolean followPending() { requireThread(); return followPending; }

    public TaskSlot transition(String reason, boolean resumeFollow) {
        requireThread();
        if (closed) throw new IllegalStateException("Session ended");
        var next = new TaskSlot(bot, release, relinquish, stats);
        next.explicitHold = explicitHold;
        next.followPending = !explicitHold && resumeFollow;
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
        followPending = false;
        ++revision;
        ++ticketNumber;
        clearCandidate();
        discardPending();
        retirePlan(state, reason);
    }

    private void retirePlan(State state, String reason) {
        if (runningOrder != null) {
            runningOrder.finish(switch (state) {
                case DONE -> Result.SUCCESS;
                case FAILED, BLOCKED -> Result.FAILED;
                default -> Result.CANCELLED;
            });
            runningOrder = null;
        }
        pause = null;
        if (executing != null) relinquish.accept(executing);
        executing = null;
        directFollow = false;
        plan = List.of();
        outcome = new Outcome(state, reason, outcome.completed());
        var old = executingTarget;
        executingTarget = null;
        if (old != null) old.cleanup.run();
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
