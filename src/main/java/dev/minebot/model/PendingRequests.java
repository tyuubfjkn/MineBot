package dev.minebot.model;

import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.metrics.RunStats;
import dev.minebot.metrics.RunStats.Result;
import dev.minebot.task.Step;
import dev.minebot.task.TaskSlot;
import dev.minebot.task.Ticket;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Future;
import java.util.function.LongSupplier;
import net.minecraft.network.chat.Component;

/** Server-thread mailbox. No callbacks from the transport retain a session, player or world. */
public final class PendingRequests {
    private static final String FALLBACK = " Try a fixed command such as /minebot command follow <name> or /minebot command stop <name>.";
    private static final int PER_TICK = 4;
    private final Access access;
    private final RunStats stats;
    private final LongSupplier millis;
    private final Map<UUID, Request> pending = new LinkedHashMap<>();
    private final PlanCodec codec = new PlanCodec();

    interface Access {
        /** A zero lifetime leaves deadlines to the dedicated transport, one per attempt. */
        default int lifetimeMs() { return 0; }
        UUID owner(BotId id);
        List<BotId> resolve(UUID owner, String selector);
        TaskSlot task(BotId id);
        boolean originalTarget(Ticket ticket, Step pointed);
        CompletionStage<String> submit(UUID owner, UUID request, IntentInput input);
        void tell(BotId id, String message);
        boolean install(Ticket ticket, List<Step> plan);
    }

    public PendingRequests(SessionManager sessions, boolean local) {
        this(new Access() {
            public int lifetimeMs() { return local ? sessions.model().noResponseTimeoutMs() : 0; }
            public UUID owner(BotId id) {
                var player = sessions.owner(id).orElse(null);
                return player != null && sessions.model().allowed(player.getUUID()) ? player.getUUID() : null;
            }
            public List<BotId> resolve(UUID owner, String selector) {
                return sessions.registry().resolve(owner, selector);
            }
            public TaskSlot task(BotId id) { return sessions.task(id).orElse(null); }
            public boolean originalTarget(Ticket ticket, Step pointed) {
                return sessions.watch().pendingTarget(ticket, pointed.action().equals("bridge_preview"),
                        pointed.count()).isPresent();
            }
            public CompletionStage<String> submit(UUID owner, UUID request, IntentInput input) {
                return sessions.model().submit(owner, request, input);
            }
            public void tell(BotId id, String message) {
                sessions.owner(id).ifPresent(player -> player.sendSystemMessage(Component.literal(
                        sessions.registry().displayName(player.getUUID(), id) + " · " + message)));
            }
            public boolean install(Ticket ticket, List<Step> plan) { return sessions.runner().install(ticket, plan); }
        }, () -> System.nanoTime() / 1_000_000, sessions.stats());
    }

    PendingRequests(Access access, LongSupplier millis, RunStats stats) {
        this.access = access;
        this.millis = millis;
        this.stats = stats;
    }

    private final class Request {
        final UUID id;
        final UUID owner;
        final IntentInput input;
        // Retain the full original allowlist for decoding, even if only one role survives.
        final Map<String, BotId> roles = new LinkedHashMap<>();
        final Map<BotId, Ticket> live = new LinkedHashMap<>();
        final long received = millis.getAsLong();
        final int lifetime = access.lifetimeMs();
        long sent;
        CompletableFuture<String> attempt;
        boolean retried;
        boolean invalidated;

        Request(UUID id, UUID owner, IntentInput input) {
            this.id = id;
            this.owner = owner;
            this.input = input;
        }

        void send() {
            sent = millis.getAsLong();
            attempt = access.submit(owner, id, input).toCompletableFuture();
        }

        // A retry has its own response window. Pausing the world does not stop that clock.
        boolean expired() {
            if (lifetime == 0) return false;
            long elapsed = millis.getAsLong() - sent;
            return elapsed < 0 || elapsed >= lifetime;
        }

        boolean rejectExpired() {
            if (!expired()) return false;
            fail("Request timed out.", Result.TIMEOUT);
            return true;
        }

        boolean detach() {
            if (!pending.remove(id, this)) return false;
            if (attempt != null && !attempt.isDone()) attempt.cancel(true);
            return true;
        }

        void discard(BotId bot) {
            live.remove(bot);
            if (live.isEmpty() && detach()) stats.requestEnded(invalidated ? Result.FAILED : Result.CANCELLED);
        }

        Ticket current(BotId bot) {
            var ticket = live.get(bot);
            if (ticket == null) return null;
            var slot = access.task(bot);
            if (slot != null && ticket.equals(slot.pending().orElse(null))) {
                if (owner.equals(access.owner(bot))) return ticket;
                invalidated = true;
                slot.reject(ticket);
            }
            discard(bot);
            return null;
        }

        void fail(Ticket ticket, String message, Result result) {
            invalidated = true;
            access.task(ticket.bot()).reject(ticket, message, result);
            access.tell(ticket.bot(), message + FALLBACK);
        }

        void fail(String message, Result result) {
            detach();
            stats.requestEnded(result);
            for (var bot : roles.values()) {
                var ticket = current(bot);
                if (ticket != null) fail(ticket, message, result);
            }
        }

        Ticket validate(String role) {
            var ticket = current(roles.get(role));
            if (ticket == null) return null;
            var target = input.pointed(role);
            if (target.isEmpty() || access.originalTarget(ticket, target.get())) return ticket;
            fail(ticket, "The original target changed or is no longer permitted. Point again.", Result.FAILED);
            return null;
        }
    }

    /** Bind roles by their names at intake, never by the iteration order of a caller's ticket map. */
    public void start(Map<BotId, Ticket> tickets, IntentInput input) {
        if (tickets.isEmpty() || input.requiresClarification()) throw unavailable();
        var first = tickets.values().iterator().next();
        var owner = access.owner(first.bot());
        if (owner == null || pending.containsKey(first.requestId())) throw unavailable();
        var request = new Request(first.requestId(), owner, input);
        var bots = access.resolve(owner, String.join(",", input.roles().values()));
        if (bots.size() != input.roles().size()) throw unavailable();
        var ids = bots.iterator();
        for (String role : input.roles().keySet()) {
            var bot = ids.next();
            request.roles.put(role, bot);
            if (input.local(role).isPresent()) continue;
            var ticket = tickets.get(bot);
            var slot = access.task(bot);
            if (ticket == null || !ticket.bot().equals(bot) || !request.id.equals(ticket.requestId())
                    || slot == null || !ticket.equals(slot.pending().orElse(null)) || !owner.equals(access.owner(bot)))
                throw unavailable();
            request.live.put(bot, ticket);
        }
        if (request.live.size() != tickets.size()) throw unavailable();
        for (var bot : request.live.keySet()) {
            if (!access.task(bot).onDiscard(tickets.get(bot), () -> request.discard(bot)))
                throw new IllegalArgumentException("Order superseded.");
        }
        pending.put(request.id, request);
        stats.requestStarted();
        request.send();
        if (request.attempt.state() == Future.State.FAILED
                && request.attempt.exceptionNow() instanceof ModelClient.Failure failure
                && failure.kind() == ModelClient.Kind.BUSY) {
            // The command owns the single receipt. The last discard settles this shared request.
            var reason = ownerReason(failure);
            request.invalidated = true;
            tickets.forEach((bot, ticket) -> access.task(bot).reject(ticket, reason));
            throw new IllegalArgumentException(reason + FALLBACK);
        }
    }

    private static IllegalArgumentException unavailable() {
        return new IllegalArgumentException("Request unavailable." + FALLBACK);
    }

    public String status(TaskSlot slot) {
        var request = slot.pending().map(t -> pending.get(t.requestId())).orElse(null);
        if (request != null) return " (" + (millis.getAsLong() - request.received) / 1000 + "s)";
        return slot.requestFailure().isEmpty() ? "" : " · " + slot.requestFailure();
    }

    /** Drain completions and expired local tickets. A retry replaces only the transport stage. */
    public void tick() {
        if (pending.isEmpty()) return;
        var ready = new ArrayList<Request>(PER_TICK);
        for (var request : pending.values()) {
            if (request.attempt.isDone() || request.expired()) ready.add(request);
            if (ready.size() == PER_TICK) break;
        }
        for (var request : ready) {
            if (pending.get(request.id) != request || request.rejectExpired()) continue;
            var attempt = request.attempt;
            switch (attempt.state()) {
                case SUCCESS -> finish(request.id, attempt.resultNow());
                case FAILED -> {
                    var problem = attempt.exceptionNow();
                    if (problem instanceof ModelClient.Failure failure && failure.retryable() && !request.retried) {
                        request.roles.keySet().forEach(request::validate);
                        if (request.live.isEmpty() || request.rejectExpired()) continue;
                        request.retried = true;
                        request.send();
                    } else request.fail(ownerReason(problem), problem instanceof ModelClient.Failure error
                            && error.kind() == ModelClient.Kind.TIMEOUT ? Result.TIMEOUT : Result.FAILED);
                }
                case CANCELLED -> request.fail("Request cancelled.", Result.CANCELLED);
                case RUNNING -> { }
            }
        }
    }

    /** Owner-facing reasons never include provider diagnostics or administrator-only states. */
    private static String ownerReason(Throwable problem) {
        if (!(problem instanceof ModelClient.Failure failure)) return "Request failed.";
        return switch (failure.kind()) {
            case BUSY -> "Service busy.";
            case BUDGET -> "Request allowance unavailable.";
            case TIMEOUT -> "Request timed out.";
            case RESPONSE -> "Unusable response.";
            case CONNECTION -> "Request interrupted.";
            case TEMPORARY -> "Service temporarily unavailable.";
            default -> "Request failed.";
        };
    }

    public void finish(UUID requestId, String result) {
        var request = pending.get(requestId);
        if (request == null || request.rejectExpired()) return;
        // Claim the response before any callback can reenter finish or stop a teammate.
        request.detach();
        request.live.forEach((bot, ticket) -> {
            var slot = access.task(bot);
            if (slot != null) slot.modelReturned(ticket);
        });
        Map<BotId, List<Step>> plans;
        try {
            plans = codec.decode(result, request.roles, request.input);
        } catch (IllegalArgumentException invalid) {
            request.fail("Invalid or unauthorized plan.", Result.FAILED);
            return;
        }
        boolean installed = false;
        boolean clarify = false;
        for (String role : request.roles.keySet()) {
            var ticket = request.validate(role);
            if (ticket == null) continue;
            if (request.rejectExpired()) return;
            var plan = plans.get(ticket.bot());
            if (plan.getFirst().action().equals("clarify")) {
                clarify = true;
                request.fail(ticket, "Please clarify the order.", Result.CLARIFY);
            } else if (access.install(ticket, plan)) installed = true;
        }
        stats.requestEnded(installed ? Result.SUCCESS : clarify ? Result.CLARIFY : Result.FAILED);
    }
}
