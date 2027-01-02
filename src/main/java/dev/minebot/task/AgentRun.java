package dev.minebot.task;

import dev.minebot.bot.BotId;
import dev.minebot.bot.ContextStore;
import dev.minebot.metrics.RunStats;
import dev.minebot.metrics.RunStats.Result;
import dev.minebot.model.*;
import dev.minebot.model.WorldSummary.Event;
import dev.minebot.team.Dispatcher;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * One game-thread mailbox per world. New speech can suspend a member while its teammates
 * keep their own active orders. Periodic snapshots never allocate a TaskSlot ticket.
 */
public final class AgentRun {
    public enum Phase { IDLE, RUNNING, SUPPLIES, BLOCKED, DONE, FAILED, CANCELLED }

    /** Authoritative, cumulative receipts for one (run, actor), including earlier plan segments. */
    public record Progress(long version, Phase phase, String action, int broken, int placed, int collected, int delivered) {
        public static Progress idle() { return new Progress(0, Phase.IDLE, "", 0, 0, 0, 0); }
        int work() { return broken + placed; }
    }

    /** A fixed order pinned to its exact task slot and ticket for the duration of an interjection. */
    public interface FixedOrder {
        Progress progress();
        boolean safeToResume();
        void cancel();
    }

    /** All methods are synchronous and game-thread only. No callback is ever passed to an HTTP worker. */
    public interface Access {
        boolean valid(UUID owner, BotId id);
        default boolean canFollow(UUID owner) { return true; }
        default boolean hasOrder(BotId id) { return false; }
        default void stopFixed(UUID owner, BotId id) {
            var fixed = suspend(id);
            if (fixed != null) fixed.cancel();
        }
        void capture(UUID run, UUID owner, BotId id);
        WorldSummary.Actor observe(UUID run, BotId id);
        Progress progress(UUID run, BotId id);
        FixedOrder suspend(BotId id);
        boolean resume(UUID run, BotId id);
        /** Preflight all roles against the captured targets and versions before installing any step. */
        boolean install(UUID run, UUID owner, Map<BotId,List<Step>> plans);
        /** Discard this sample and only stop the named run, never a newer ticket. */
        void release(UUID run, BotId id);
        void tell(UUID owner, String message);
    }

    private final Access access;
    private final Supplier<? extends AgentTransport> client;
    private final RunStats stats;
    private final Map<BotId, Member> current = new LinkedHashMap<>();
    private final Set<Run> runs = new LinkedHashSet<>();
    private record Scope(UUID owner, Set<BotId> targets) {}
    private final ConversationLog conversations;
    private int interval = 10;

    public AgentRun(Access access, Supplier<? extends AgentTransport> client, RunStats stats) {
        this(access, client, stats, ContextStore.memory());
    }

    public AgentRun(Access access, Supplier<? extends AgentTransport> client, RunStats stats, ContextStore store) {
        this.access = access;
        this.client = client;
        this.stats = stats;
        this.conversations = new ConversationLog(store);
    }

    private static final class Member {
        final BotId id;
        final String role;
        final Run run;
        Member previous;
        FixedOrder fixed;
        boolean unresolvedHold;
        long revision;
        Progress progress = Progress.idle();
        List<Step> approved = List.of();
        boolean installed, stalled, rechecking, needsPlan, progressed;
        boolean survivalAtStart, followRevoked, approachesOwner;
        int stalls;

        Member(BotId id, String role, Run run) {
            this.id = id;
            this.role = role;
            this.run = run;
        }

        int remaining() {
            int limit = run.shares.isEmpty() ? run.limits.iron() + run.limits.bridge()
                    : run.shares.getOrDefault(role, 0);
            return Math.max(0, limit - progress.work());
        }

        boolean released() { return run.released.get(id) == this; }

        /** A quantity change can retain an approved suffix such as return + deliver, never add one. */
        boolean keepsWork(List<Step> proposed) {
            if (!proposed.getFirst().action().equals(run.activity)) return false;
            if (proposed.size() == 1) return true;
            int start = approved.size() - proposed.size();
            return start >= 0 && approved.get(start).action().equals(run.activity)
                    && approved.subList(start + 1, approved.size()).equals(proposed.subList(1, proposed.size()));
        }

        /** Retain verified contributions on the run even after an actor leaves or is reassigned. */
        void record(Progress now) {
            var previous = progress;
            run.broken += now.broken() - previous.broken();
            run.placed += now.placed() - previous.placed();
            run.collected += now.collected() - previous.collected();
            run.delivered += now.delivered() - previous.delivered();
            progressed |= now.work() > previous.work() || now.collected() > previous.collected()
                    || now.delivered() > previous.delivered();
            progress = now;
        }

        boolean stalledThisRound() {
            if (!installed || progressed || Set.of("follow", "retreat", "hold").contains(progress.action())) {
                progressed = false;
                stalls = 0;
                return false;
            }
            return ++stalls >= 3;
        }
    }

    private static final class Run {
        // Bind the delivery verb to its direct object. In "send a report about the ore"
        // the report is being sent, so mentioning ore later cannot require an item receipt.
        private static final String ITEMS =
                "(?:all\\s+(?:of\\s+)?)?(?:(?:the|these|those|your|my|any)\\s+)?"
                        + "(?:(?:collected\\s+)?(?:drops?|items?|loot|materials?|ore"
                        + "|(?:raw\\s+)?iron(?:\\s+ore)?(?:\\s+(?:blocks?|drops?))?)"
                        + "|it|them|everything|whatever|what\\s+you\\s+(?:collect|find|mine|pick\\s+up))"
                        + "(?=\\s*(?:[.!?,;]|$)|\\s+(?:back|over|to|here|please|now|and|then|when|you|that|from)\\b)";
        private static final Pattern HANDOFF = Pattern.compile(
                "\\b(?:deliver|bring|give|hand|pass|toss|send)\\s+(?:(?:back|over|me)\\s+){0,2}" + ITEMS
                        + "|\\b(?:deliver|bring back)(?: to me)?\\s*(?:[.!?,;]|$)"
                        + "|带回来|交给|带给|送过来|送给|交付|送回来|递给");
        final UUID id = UUID.randomUUID();
        final UUID owner;
        final Scope scope;
        final TalkIntent intent;
        final boolean replacing;
        boolean detached;
        int detachedLimit;
        String utterance;
        final AgentTransport transport;
        final Map<BotId, Member> members = new LinkedHashMap<>();
        // Keep the exact audience until this run ends, without offering spent roles another ticket.
        final Map<BotId, Member> released = new LinkedHashMap<>();
        final FeedbackScheduler clock = new FeedbackScheduler();
        final List<String> recent = new ArrayList<>(), updates = new ArrayList<>();
        final String goal, backgroundGoal;
        WorkLimits limits;
        Map<String, Integer> shares = Map.of();
        String question = "";
        Flight flight;
        final long received = System.nanoTime();
        boolean awaiting, fresh = true, retried, measured, deferredQuestion, deliveryRequired, negated;
        int broken, placed, collected, delivered;
        String activity = "";

        ContextStore.Key key() { return ConversationLog.key(transport, owner, scope.targets()); }

        Run(Scope scope, AgentTransport transport, String goal, int interval, TalkIntent intent, boolean replacing) {
            this.scope = scope;
            this.owner = scope.owner();
            this.intent = intent;
            this.replacing = replacing;
            this.transport = transport;
            this.utterance = goal;
            this.goal = goal;
            this.backgroundGoal = WorldSummary.Exchange.context(goal);
            this.limits = intent == TalkIntent.ORDER ? WorkLimits.parse(goal) : WorkLimits.NONE;
            this.negated = intent == TalkIntent.WITHDRAW;
            this.deliveryRequired = HANDOFF.matcher(goal.toLowerCase(Locale.ROOT)).find();
            clock.interval(interval);
        }

        void clarify(String answer) {
            utterance = answer;
            boolean installed = members.values().stream().anyMatch(m -> m.installed);
            negated |= WorkLimits.negated(answer);
            deliveryRequired |= HANDOFF.matcher(answer.toLowerCase(Locale.ROOT)).find();
            var next = negated || intent != TalkIntent.ORDER ? WorkLimits.NONE : limits.clarified(goal, answer, installed);
            if (installed && (next.iron() != limits.iron() || next.bridge() != limits.bridge() || negated)) {
                // The existing ticket still authorizes the older amount. It must not be resumed.
                int left = Math.max(0, next.iron() + next.bridge() - broken - placed);
                var reduced = new LinkedHashMap<String, Integer>();
                for (var m : members.values()) {
                    m.needsPlan = true;
                    if (!shares.isEmpty()) reduced.put(m.role, m.progress.work());
                }
                // Match the original stable round robin, never borrowing another actor's unused share.
                for (int round = 0; !reduced.isEmpty() && left > 0 && round < next.iron() + next.bridge(); round++) {
                    for (var m : members.values()) {
                        if (m.remaining() <= round) continue;
                        reduced.merge(m.role, 1, Integer::sum);
                        if (--left == 0) break;
                    }
                }
                shares = Map.copyOf(reduced);
            }
            limits = next;
            awaiting = false;
            fresh = true;
            addUpdate(this, WorldSummary.Exchange.context(answer));
            clock.nextSegment();
        }

        boolean complete(List<Member> eligible) {
            if (members.size() != eligible.size() || negated
                    || WorkLimits.mentionsWork(goal) && limits.iron() + limits.bridge() == 0
                    || broken < limits.iron() || placed < limits.bridge()
                    || deliveryRequired && (collected == 0 || delivered < collected)) return false;
            return eligible.stream().allMatch(m -> m.installed && m.progress.phase() == Phase.DONE);
        }

        void remember(String event) {
            if (recent.size() == 4) recent.removeFirst();
            recent.add(event);
        }
    }

    /** Role revisions prevent an interrupted member from using the old reply even after restoration. */
    private record Stamp(long revision, long version, Phase phase) {
        Stamp(Member member) { this(member.revision, member.progress.version(), member.progress.phase()); }
    }

    private record Flight(WorldSummary summary, Map<String, Stamp> stamps,
                          CompletableFuture<AgentDecision> result) {}

    public int interval() { return interval; }

    public void interval(int seconds) {
        if (seconds < 5 || seconds > 60) throw new IllegalArgumentException("Expected 5–60 seconds.");
        interval = seconds;
        for (var run : runs) run.clock.interval(seconds);
    }

    public boolean assigned(BotId id) {
        var m = current.get(id);
        return m != null && !m.released();
    }

    public boolean unresolvedHold(BotId id) {
        var member = current.get(id);
        return member != null && member.unresolvedHold;
    }

    public String status(BotId id) {
        var m = current.get(id);
        if (m == null || m.released()) return "";
        if (m.run.awaiting) return " · AI awaiting clarification";
        if (m.stalled) return " · AI paused, no progress";
        if (m.progress.phase() == Phase.SUPPLIES) return " · AI awaiting supplies";
        if (m.run.flight != null) return " · AI response pending";
        return m.run.fresh ? " · AI queued" : " · AI active";
    }

    public boolean suspended(BotId id) {
        var member = current.get(id);
        return member != null && !member.released()
                && (!member.installed || member.run.awaiting || member.stalled || member.rechecking);
    }

    /** The original receipts and site survive a stall. Never restart input before a fresh decision. */
    public boolean resume(UUID owner, BotId id) {
        var m = current.get(id);
        if (m == null || !m.stalled || !m.run.owner.equals(owner)) return false;
        if (!access.valid(owner, id) || client.get() != m.run.transport || !m.run.transport.allowed(owner)
                || !m.progress.equals(access.progress(m.run.id, id))) {
            cancel(id);
            throw new IllegalArgumentException("The original task is no longer valid.");
        }
        if (m.run.transport.exhausted()) throw new IllegalArgumentException("No model requests left.");
        m.stalled = false;
        m.rechecking = true;
        m.stalls = 0;
        m.run.clock.nextSegment();
        send(m.run);
        return true;
    }

    private Scope scope(UUID owner, List<BotId> targets) {
        if (targets.isEmpty() || targets.size() > 255 || new HashSet<>(targets).size() != targets.size())
            throw new IllegalArgumentException("Choose online companions.");
        for (var id : targets) {
            var old = current.get(id);
            if (!access.valid(owner, id) || old != null && !old.run.owner.equals(owner))
                throw new IllegalArgumentException("Companion unavailable.");
        }

        return new Scope(owner, Set.copyOf(targets));
    }

    /** Local-only management. Validate the entire audience before reading anything about it. */
    public List<String> context(UUID owner, List<BotId> targets, String op, String argument) {
        var scope = scope(owner, targets);
        var transport = client.get();
        if (op.equals("clear")) clearRuns(scope);
        return conversations.manage(ConversationLog.key(transport, owner, scope.targets()), op, argument, transport);
    }

    private void clearRuns(Scope scope) {
        // Cut incoming references first. An intervening question may outlive the ticket underneath it.
        for (var run : runs) {
            if (run.scope.equals(scope)) run.detached = true;
            for (var m : run.members.values()) {
                if (m.previous != null && m.previous.run.scope.equals(scope)) m.previous = null;
            }
        }
        for (var run : List.copyOf(runs)) {
            if (!run.scope.equals(scope)) continue;
            for (var m : List.copyOf(run.members.values())) {
                // A question may suspend another roster or a fixed ticket. Never release an ambiguous hold.
                if (current.get(m.id) == m && !m.unresolvedHold) restore(m);
                else retire(m);
            }
        }
    }

    private boolean sameAudience(Run run) {
        return !run.detached && run.scope.targets().stream()
                .allMatch(id -> current.get(id) != null && current.get(id).run == run);
    }

    public String talk(UUID owner, List<BotId> targets, String text) {
        IntentInput.talk(text);
        var scope = scope(owner, targets);
        var intent = TalkIntent.classify(text);
        if (intent == TalkIntent.STOP) {
            hardStop(owner, targets);
            return "已停止，伙伴原地待命。";
        }

        var first = current.get(targets.getFirst());
        var prior = first == null ? null : first.run;
        boolean same = prior != null && prior.scope.equals(scope) && sameAudience(prior);
        if (same && prior.intent == TalkIntent.ORDER && !prior.negated
                && !prior.shares.isEmpty() && prior.limits.lowersTotal(text))
            return lowerTotal(prior, text);
        boolean answering = same && prior.awaiting && prior.intent != TalkIntent.UNCLEAR
                && (WorkLimits.quantityAnswer(text) || intent == TalkIntent.CHAT
                || intent == TalkIntent.ORDER && prior.intent == TalkIntent.ORDER
                && !TalkIntent.replacesQuestion(text) && !WorkLimits.changesSkill(prior.goal, text));
        boolean busy = targets.stream().anyMatch(id -> current.containsKey(id) || access.hasOrder(id));
        boolean replacing = !answering && (intent == TalkIntent.ORDER || intent == TalkIntent.WITHDRAW) && busy;
        // Freeze and retire before transport checks or sampling. Even a failed replacement revokes consent.
        if (replacing) hardStop(owner, targets);
        if (!answering && busy && intent == TalkIntent.CHAT && (prior == null || !prior.fresh))
            intent = TalkIntent.UNCLEAR;
        var transport = client.get();
        if (answering || intent != TalkIntent.UNCLEAR) {
            if (!transport.allowed(owner))
                throw new IllegalArgumentException("AI unavailable. Use /minebot config model setup or contact the server owner.");
            if (transport.exhausted()) throw new IllegalArgumentException("No requests left. Check /minebot config model limit.");
        }
        if (answering) {
            // Answering a question cannot silently move the original site, even before the first plan.
            prior.clarify(text);
            if (prior.negated) List.copyOf(prior.members.values()).forEach(this::discardPrevious);
            else if (!prior.shares.isEmpty() && prior.members.values().stream().anyMatch(m -> m.remaining() > 0))
                releaseSpent(prior);
            send(prior);
            return "Received.";
        }

        var run = new Run(scope, transport, text, interval, intent, replacing);
        if (same && !replacing && prior.fresh && !prior.awaiting) {
            if (prior.question.isEmpty()) run.updates.addAll(prior.updates);
            addUpdate(run, prior.backgroundGoal);
        }
        // Capture the entire selection before freezing or replacing even the first previous order.
        try {
            for (var id : targets) {
                var member = new Member(id, "b" + (run.members.size() + 1), run);
                member.survivalAtStart = access.canFollow(owner);
                run.members.put(id, member);
                access.capture(run.id, owner, id);
            }
        } catch (RuntimeException unavailable) {
            run.members.keySet().forEach(id -> access.release(run.id, id));
            throw new IllegalArgumentException("Cannot sample the selected companions.");
        }
        runs.add(run);
        for (var m : List.copyOf(run.members.values())) {
            var old = current.put(m.id, m);
            // Holds belong to each ticket, even if an intervening question changes the recipient set.
            m.unresolvedHold = intent == TalkIntent.UNCLEAR || old != null && old.unresolvedHold;
            if (old != null) {
                old.revision++;
                if (!old.installed && !(same && intent == TalkIntent.QUESTION && old.released())) {
                    m.previous = old.previous;
                    old.previous = null;
                    m.fixed = old.fixed;
                    old.fixed = null;
                    retire(old);
                } else {
                    m.previous = old;
                    discardIfIdle(old.run);
                }
            }
            var fixed = access.suspend(m.id);
            if (old == null) m.fixed = fixed;
            if (run.negated) discardPrevious(m);
        }
        if (intent == TalkIntent.UNCLEAR) {
            run.awaiting = true;
            return "已暂停。请明确说要做什么，或说“停止”。";
        }
        send(run);
        return "Received.";
    }

    private String lowerTotal(Run run, String text) {
        try {
            cancelFlight(run);
            run.awaiting = false;
            // Chat can arrive between a world effect and the next regular progress sample.
            refresh(run);
            if (!sameAudience(run) || run.members.values().stream().anyMatch(m ->
                    !m.installed || m.stalled || m.progress.phase() != Phase.RUNNING
                            || !m.progress.action().equals(run.activity))) {
                stop(run, "");
                return "原任务已停止。请重新确认任务和目标。";
            }
            // Retain the original target lock but freeze the older, larger work ticket.
            for (var member : run.members.values()) {
                member.rechecking = true;
                access.suspend(member.id);
            }
            run.clarify(text);
            int done = run.broken + run.placed;
            if (done >= run.limits.iron() + run.limits.bridge()) {
                stop(run, "");
                return "已达到新上限，任务已停止。实际完成 " + done + " 块。";
            }
            if (run.members.values().stream().noneMatch(m -> m.remaining() > 0)) {
                stop(run, "");
                return "原计划额度已用完，任务已停止。实际完成 " + done + " 块。";
            }
            releaseSpent(run);
            recordWork(run, "paused");
            send(run);
            return "Received.";
        } catch (RuntimeException invalid) {
            stop(run, "");
            throw new IllegalArgumentException("原任务已停止。请重新确认任务和目标。");
        }
    }

    private void releaseSpent(Run run) {
        for (var member : List.copyOf(run.members.values())) {
            if (!member.needsPlan || member.remaining() > 0 || !member.progress.action().equals(run.activity)) continue;
            run.members.remove(member.id);
            run.released.put(member.id, member);
            member.installed = false;
            access.release(run.id, member.id);
        }
    }

    private void hardStop(UUID owner, List<BotId> targets) {
        for (var id : targets) {
            cancel(id);
            access.stopFixed(owner, id);
        }
    }

    /** A trip out of survival permanently disallows follow on this generation, even on same-tick return. */
    public void disableFollow(BotId id) {
        for (var m = current.get(id); m != null; m = m.previous) {
            m.followRevoked = true;
            if (m.approachesOwner || m.fixed != null && m.fixed.progress().action().equals("follow")) {
                cancel(id);
                return;
            }
        }
    }

    public void forget(BotId id) {
        detach(Objects.requireNonNull(id));
        cancel(id);
        conversations.reset(id);
    }

    public void depart(BotId id) {
        cancel(id);
        detach(id);
        conversations.depart(id);
    }

    // Neither final retirement nor a surviving teammate's reply may recreate erased context.
    private void detach(BotId id) {
        for (var run : runs) {
            if (run.detached || id != null && !run.scope.targets().contains(id)) continue;
            // A surviving role keeps this exact roster's last cap, never its history or permissions.
            run.detachedLimit = conversations.limit(run.key());
            run.detached = true;
        }
    }

    private static void addUpdate(Run run, String text) {
        if (run.updates.size() == 4) run.updates.removeFirst();
        run.updates.add(text);
    }

    public void event(BotId id, Event event) {
        var member = current.get(id);
        if (member != null) member.run.clock.event(event);
    }

    public void cancel(BotId id) {
        var member = current.remove(id);
        if (member != null) retire(member);
    }

    public void cancelAll() {
        detach(null);
        cancelRuns();
        conversations.reset(null);
    }

    public void cancelRuns() {
        for (var id : List.copyOf(current.keySet())) cancel(id);
    }

    public void endSession() {
        cancelRuns();
        conversations.endSession();
    }

    /** Discard outstanding authority. Only compact, confirmed notes may move to a new provider. */
    public void providerChanged(AgentTransport before, AgentTransport after) {
        if (after == null) {
            endSession();
            return;
        }
        cancelRuns();
        conversations.providerChanged(before == null ? "" : before.contextKey(), after.contextKey());
    }

    /** The original audience changed. A private question may be holding another old ticket. */
    private void invalidateTeam(Run run) {
        run.detached = true;
        for (var other : List.copyOf(run.members.values())) {
            var latest = current.get(other.id);
            if (latest != null && latest.previous == other) latest.previous = null;
            retire(other);
        }
    }

    private void retire(Member member) {
        var run = member.run;
        if (run.released.remove(member.id, member)) {
            current.remove(member.id, member);
            invalidateTeam(run);
            return;
        }
        if (!run.members.remove(member.id, member)) return;
        current.remove(member.id, member);
        if (run.members.isEmpty()) {
            run.released.forEach(current::remove);
            run.released.clear();
            runs.remove(run);
            recordWork(run, "stopped");
        }
        discardIfIdle(run);
        access.release(run.id, member.id);
        discardPrevious(member);
    }

    private void discardPrevious(Member member) {
        var old = member.previous;
        var fixed = member.fixed;
        member.previous = null;
        member.fixed = null;
        if (old != null) retire(old);
        if (fixed != null) fixed.cancel();
    }

    private boolean active(Member m) {
        return current.get(m.id) == m && m.progress.phase() != Phase.SUPPLIES && !m.run.awaiting && !m.stalled;
    }

    private void discardIfIdle(Run run) {
        if (run.flight != null && run.members.values().stream().noneMatch(this::active)) cancelFlight(run);
    }

    private void cancelFlight(Run run) {
        if (run.flight != null) {
            var old = run.flight;
            run.flight = null;
            old.result.cancel(true);
            stats.requestEnded(Result.CANCELLED);
        }
    }

    public void tick() {
        if (runs.isEmpty()) return;
        for (var run : List.copyOf(runs)) {
            if (!runs.contains(run)) continue;
            try {
                refresh(run);
                if (run.members.values().stream().noneMatch(this::active)) {
                    discardIfIdle(run);
                    continue;
                }
                run.clock.advance();
                if (run.flight != null && run.flight.result.isDone()) finish(run);
            } catch (RuntimeException invalid) {
                stop(run, "AI task stopped. Check the original target and permissions.");
            }
        }
        // New user speech wins over periodic refreshes. A busy provider never creates an HTTP backlog.
        int sent = 0;
        for (boolean fresh : new boolean[] {true, false}) {
            for (var run : List.copyOf(runs)) {
                if (run.fresh == fresh && send(run) && ++sent == 4) return;
            }
        }
    }

    private void refresh(Run run) {
        if (run.released.keySet().stream().anyMatch(id -> !access.valid(run.owner, id) || access.hasOrder(id))) {
            invalidateTeam(run);
            return;
        }
        if (client.get() != run.transport || !run.transport.allowed(run.owner)) {
            stop(run, "");
            return;
        }
        for (var member : List.copyOf(run.members.values())) {
            if (current.get(member.id) != member) continue;
            if (!access.valid(run.owner, member.id)) {
                depart(member.id);
                continue;
            }
            if (!member.installed || run.awaiting || member.stalled) continue;
            var before = member.progress;
            var now = access.progress(run.id, member.id);
            if (now.phase() == Phase.CANCELLED || now.phase() == Phase.IDLE || now.version() < before.version()
                    || now.broken() < before.broken() || now.placed() < before.placed()
                    || now.collected() < before.collected() || now.delivered() < before.delivered()
                    || now.delivered() > now.collected()) {
                cancel(member.id);
                continue;
            }
            if (before.equals(now)) continue;
            member.record(now);
            recordWork(run, now.phase() == Phase.RUNNING ? "running" : "paused");
            if (before.phase() == Phase.SUPPLIES) run.clock.event(Event.SUPPLIES_READY);
            if (now.phase() == Phase.SUPPLIES) {
                member.revision++;
            } else if (now.phase() == Phase.DONE || now.phase() == Phase.BLOCKED || now.phase() == Phase.FAILED) {
                run.remember(now.phase().name().toLowerCase(Locale.ROOT));
                run.clock.nextSegment();
            } else if (now.version() != before.version()) {
                run.remember("step_complete");
            }
        }
        if (run.members.values().stream().anyMatch(m -> m.needsPlan) && !sameAudience(run)) {
            invalidateTeam(run);
            return;
        }
        if (run.deferredQuestion && run.members.values().stream().allMatch(this::active)) {
            run.deferredQuestion = false;
            run.clock.nextSegment();
        }
    }

    private WorldSummary.Role snapshot(Member member) {
        var p = member.progress;
        String activeGoal = "";
        if (member.previous != null) {
            var old = member.previous.run;
            p = member.previous.released() ? Progress.idle() : access.progress(old.id, member.id);
            // Never transfer a private goal into a team conversation, or vice versa.
            activeGoal = old.scope.equals(member.run.scope) ? old.backgroundGoal : p.action();
        } else if (member.fixed != null) {
            p = member.fixed.progress();
            activeGoal = p.action();
        }
        return new WorldSummary.Role(access.observe(member.run.id, member.id), p.action(),
                p.phase().name().toLowerCase(Locale.ROOT), p.broken(), p.placed(), p.collected(), p.delivered(),
                member.remaining(), activeGoal);
    }

    private boolean send(Run run) {
        if (run.flight != null || run.awaiting || !run.clock.due() || !runs.contains(run)
                || run.members.values().stream().noneMatch(this::active)) return false;
        if (run.transport.exhausted()) {
            stop(run, "Local request limit reached. Check /minebot config model limit.");
            return false;
        }
        if (!run.transport.available()) return false;
        try {
            var roles = new LinkedHashMap<String, WorldSummary.Role>();
            var stamps = new LinkedHashMap<String, Stamp>();
            for (var m : run.members.values()) {
                if (!active(m)) continue;
                if (!access.valid(run.owner, m.id)) throw new IllegalArgumentException();
                roles.put(m.role, snapshot(m));
                stamps.put(m.role, new Stamp(m));
            }
            var view = run.detached ? null : conversations.view(run.key(), run.transport.contextCapacity());
            // Only the initial request carries the current instruction verbatim. Keep local limits unchanged.
            var goal = run.fresh && run.question.isEmpty() && run.activity.isEmpty() ? run.goal : run.backgroundGoal;
            var summary = new WorldSummary(goal, run.updates, run.question, roles, run.clock.events(),
                    run.recent, run.limits, view == null ? List.of() : view.history(),
                    switch (run.intent) {
                        case QUESTION -> "question";
                        case WITHDRAW -> "withdrawal";
                        default -> run.replacing ? "replacement" : "";
                    }, view == null ? List.of() : view.notes(),
                    view == null ? run.detachedLimit : view.limit());
            var future = run.transport.decide(run.owner, UUID.randomUUID(), summary);
            run.flight = new Flight(summary, stamps, future);
            run.clock.sent();
            run.fresh = false;
            stats.requestStarted();
            return true;
        } catch (RuntimeException unavailable) {
            stop(run, "Cannot create a safe world summary.");
            return false;
        }
    }

    private void finish(Run run) {
        var flight = run.flight;
        run.flight = null;
        var reply = flight.result;
        if (reply.state() != Future.State.SUCCESS) {
            Throwable error = reply.isCancelled() ? null : reply.exceptionNow();
            var failure = error instanceof ModelClient.Failure f ? f : null;
            stats.requestEnded(reply.isCancelled() ? Result.CANCELLED
                    : failure != null && failure.kind() == ModelClient.Kind.TIMEOUT ? Result.TIMEOUT : Result.FAILED);
            if (failure != null && failure.retryable() && !run.retried && !run.transport.exhausted()) {
                run.retried = true;
                run.clock.nextSegment();
            } else stop(run, failureReason(failure));
            return;
        }
        run.retried = false;
        if (!run.measured) {
            stats.modelLatency(System.nanoTime() - run.received);
            run.measured = true;
        }
        var eligible = new ArrayList<Member>();
        for (var m : run.members.values()) {
            if (!active(m)) continue;
            var stamp = flight.stamps.get(m.role);
            if (stamp == null || stamp.revision != m.revision) continue;
            if (!stamp.equals(new Stamp(m))) {
                stats.requestEnded(Result.CANCELLED);
                run.clock.nextSegment();
                return;
            }
            eligible.add(m);
        }
        if (eligible.isEmpty()) {
            stats.requestEnded(Result.CANCELLED);
            run.clock.nextSegment();
            return;
        }
        var choice = reply.resultNow();
        // "Don't stop" may release the interrupted ticket, never create a new action.
        if (choice.kind() == AgentDecision.Kind.CONTINUE && TalkIntent.keepsGoing(run.goal))
            choice = new AgentDecision(AgentDecision.Kind.REPLY, choice.message(), Map.of(), 0);
        Result result = Result.FAILED;
        try {
            if (run.intent != TalkIntent.ORDER && choice.kind() != AgentDecision.Kind.REPLY
                    && choice.kind() != AgentDecision.Kind.ASK) {
                // Refusing unsolicited work cannot replace a still-safe ticket or lift a hold.
                for (var m : eligible) {
                    if (run.intent != TalkIntent.QUESTION) retire(m);
                    else if (m.unresolvedHold) run.awaiting = true;
                    else restore(m);
                }
                access.tell(run.owner, "没有收到明确的行动指令，请说明要做什么。");
                return;
            }
            if (!choice.message().isEmpty()) IntentInput.talk(choice.message());
            if (choice.kind() == AgentDecision.Kind.PLAN || choice.kind() == AgentDecision.Kind.CONTINUE
                    || choice.kind() == AgentDecision.Kind.REPLY) {
                boolean paused = false;
                for (var iterator = eligible.iterator(); iterator.hasNext();) {
                    var member = iterator.next();
                    if (!member.stalledThisRound()) continue;
                    iterator.remove();
                    paused = true;
                    member.stalled = true;
                    access.suspend(member.id);
                }
                if (paused) access.tell(run.owner,
                        "Paused after three rounds without progress. Check the site and use /minebot command resume <name>.");
                if (eligible.isEmpty()) return;
            }
            switch (choice.kind()) {
                case PLAN -> install(run, flight.summary, choice, eligible);
                case CONTINUE -> {
                    if (eligible.stream().anyMatch(m -> !m.installed || m.needsPlan || m.progress.phase() != Phase.RUNNING))
                        throw new IllegalArgumentException("There is no active step to continue.");
                    for (var m : eligible) {
                        if (m.rechecking && !access.resume(run.id, m.id))
                            throw new IllegalArgumentException("The previous step is no longer safe.");
                        m.rechecking = false;
                    }
                }
                case REPLY -> {
                    for (var member : eligible) {
                        if (member.needsPlan || run.negated && !member.installed) retire(member);
                        else if (member.unresolvedHold && !TalkIntent.continuesAction(run.goal,
                                flight.summary.actors().get(member.role).action())) run.awaiting = true;
                        else if (!member.installed) restore(member);
                        else if (member.rechecking) {
                            if (!access.resume(run.id, member.id)) retire(member);
                            else member.rechecking = false;
                        }
                        // A routine status reply does not replace or end an installed plan.
                    }
                }
                case ASK -> {
                    if (eligible.size() != run.members.size()) {
                        // A partial turn cannot put absent members on hold. Re-sample on reunion.
                        run.deferredQuestion = true;
                        result = Result.CANCELLED;
                        return;
                    }
                    run.awaiting = true;
                    run.question = WorldSummary.Exchange.context(choice.message());
                    for (var member : eligible) {
                        member.rechecking = member.installed;
                        access.suspend(member.id);
                    }
                }
                case FINISH -> {
                    // Only verified world effects can be described as successful work.
                    boolean partial = !run.complete(eligible);
                    int done = run.broken + run.placed;
                    for (var member : eligible) retire(member);
                    recordWork(run, partial ? "ended" : "finished");
                    access.tell(run.owner, partial ? "Task ended early. Verified blocks: " + done + "." : "Task complete.");
                }
            }
            remember(run, choice);
            result = choice.kind() == AgentDecision.Kind.ASK ? Result.CLARIFY : Result.SUCCESS;
            if (!choice.message().isEmpty() && choice.kind() != AgentDecision.Kind.FINISH)
                access.tell(run.owner, choice.message());
        } catch (IllegalArgumentException invalid) {
            for (var m : eligible) retire(m);
            access.tell(run.owner, invalid.getMessage() == null ? "AI action refused." : invalid.getMessage());
        } finally {
            stats.requestEnded(result);
        }
    }

    private void remember(Run run, AgentDecision choice) {
        if (run.detached) return;
        String response = switch (choice.kind()) {
            case REPLY, ASK -> choice.message();
            case PLAN -> choice.message().isEmpty() ? "plan_started" : choice.message();
            case FINISH -> "verified: broken=" + run.broken + ", placed=" + run.placed + ", delivered=" + run.delivered;
            default -> "";
        };
        if (response.isEmpty() || run.utterance == null && choice.kind() != AgentDecision.Kind.FINISH) return;
        String player = run.utterance == null ? run.goal : run.utterance;
        run.utterance = null;
        if (run.transport.sensitive(player) || run.transport.sensitive(response)) return;
        conversations.add(run.key(), new WorldSummary.Exchange(player, response), run.transport.contextCapacity());
    }

    private void recordWork(Run run, String state) {
        if (run.detached || run.activity.isEmpty()) return;
        int limit = switch (run.activity) {
            case "mine_iron" -> run.limits.iron();
            case "bridge" -> run.limits.bridge();
            default -> 0;
        };
        String task = "task: " + run.activity + (limit > 0 ? " target=" + limit : "") + " " + state;
        String receipt = "verified: broken=" + run.broken + ", placed=" + run.placed
                + ", collected=" + run.collected + ", delivered=" + run.delivered;
        if (ContextStore.validNote(task) && ContextStore.validNote(receipt))
            conversations.progress(run.key(), task, receipt);
    }

    private void install(Run run, WorldSummary summary, AgentDecision decision, List<Member> members) {
        var offered = Dispatcher.shares(decision, summary);
        boolean firstWork = run.shares.isEmpty() && !offered.isEmpty();
        if (firstWork) run.shares = offered;
        var plans = new LinkedHashMap<BotId, List<Step>>();
        for (var m : members) {
            if (!active(m) || !access.valid(run.owner, m.id)) throw new IllegalArgumentException("Companion unavailable.");
            var proposed = decision.plans().get(m.role);
            if (m.needsPlan && !m.keepsWork(proposed))
                throw new IllegalArgumentException("数量调整仅限当前工作。");
            boolean survival = access.canFollow(run.owner);
            if ((m.followRevoked || m.survivalAtStart != survival) && proposed.stream().anyMatch(Step::approachesOwner))
                throw new IllegalArgumentException("游戏模式已改变。请重新下达跟随、返回或撤退指令。");
            if (!survival && proposed.stream().anyMatch(step -> step.action().equals("follow")))
                throw new IllegalArgumentException("已停止跟随。请在生存模式下重新下达跟随指令。");
            int bound = Math.min(m.remaining(), offered.getOrDefault(m.role, 0));
            plans.put(m.id, Dispatcher.validate(decision.plans().get(m.role),
                    summary.actors().get(m.role), snapshot(m), bound));
        }
        if (!access.install(run.id, run.owner, Collections.unmodifiableMap(plans)))
            throw new IllegalArgumentException("Cannot start the plan. Check the original target and supplies.");
        // A preparatory hold can precede real work. Keep that work as the task through delivery.
        if (run.shares.isEmpty() || firstWork)
            run.activity = plans.values().stream().flatMap(List::stream).map(Step::action)
                    .filter(action -> action.equals("mine_iron") || action.equals("bridge")).findFirst()
                    .orElse(plans.values().iterator().next().getFirst().action());
        for (var m : members) {
            if (!active(m)) continue;
            discardPrevious(m);
            m.installed = true;
            m.approved = plans.get(m.id);
            m.approachesOwner = m.approved.stream().anyMatch(Step::approachesOwner);
            m.rechecking = false;
            m.needsPlan = false;
            run.deliveryRequired |= m.approved.stream().anyMatch(s -> s.action().equals("deliver"));
            m.record(access.progress(run.id, m.id));
        }
        if (firstWork && run.limits.defaulted())
            access.tell(run.owner, "No quantity given. The limit for this task is one block.");
        run.remember("plan_started");
        recordWork(run, "started");
    }

    private void restore(Member member) {
        var old = member.previous;
        var fixed = member.fixed;
        if (old == null && fixed == null) {
            retire(member);
            return;
        }
        boolean safe = access.valid(member.run.owner, member.id) && (old == null ? fixed.safeToResume()
                : old.released() || !old.needsPlan && access.resume(old.run.id, member.id));
        if (!safe) {
            retire(member);
            access.tell(member.run.owner, "The previous task is no longer safe to resume.");
            return;
        }
        member.previous = null;
        member.fixed = null;
        retire(member);
        if (old != null) current.put(old.id, old);
    }

    private void stop(Run run, String reason) {
        for (var member : List.copyOf(run.members.values())) {
            if (current.get(member.id) == member) retire(member);
        }
        if (!reason.isEmpty()) access.tell(run.owner, reason);
    }

    private static String failureReason(ModelClient.Failure failure) {
        if (failure == null) return "AI request cancelled.";
        return failure.explanation();
    }
}
