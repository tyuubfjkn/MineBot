package dev.minebot.model;

import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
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
import java.util.function.LongSupplier;
import net.minecraft.network.chat.Component;

/** Server-thread mailbox. No callbacks from the transport retain a session, player or world. */
public final class PendingRequests {
    private static final String FALLBACK = " Try a fixed command such as {follow} or {stop}.";
    private static final int PER_TICK = 4;
    private final Access access;
    private final LongSupplier millis;
    private final Map<UUID, Request> pending = new LinkedHashMap<>();
    private final PlanCodec codec = new PlanCodec();

    interface Access {
        UUID owner(BotId id);
        TaskSlot task(BotId id);
        boolean originalTarget(Ticket ticket, Step pointed);
        CompletionStage<String> submit(UUID owner, UUID request, IntentInput input);
        void tell(BotId id, String message);
        void install(Ticket ticket, List<Step> plan);
    }

    public PendingRequests(SessionManager sessions) {
        this(new Access() {
            public UUID owner(BotId id) {
                var player = sessions.owner(id).orElse(null);
                return player != null && sessions.model().allowed(player.getUUID()) ? player.getUUID() : null;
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
            public void install(Ticket ticket, List<Step> plan) { sessions.runner().install(ticket, plan); }
        }, () -> System.nanoTime() / 1_000_000);
    }

    PendingRequests(Access access, LongSupplier millis) {
        this.access = access;
        this.millis = millis;
    }

    private final class Request {
        final Ticket ticket;
        final UUID owner;
        final IntentInput input;
        final long received = millis.getAsLong();
        CompletableFuture<String> attempt;
        boolean retried;

        Request(Ticket ticket, UUID owner, IntentInput input) {
            this.ticket = ticket;
            this.owner = owner;
            this.input = input;
        }

        void send() {
            attempt = access.submit(owner, ticket.requestId(), input).toCompletableFuture();
        }

        void cancel() {
            if (pending.remove(ticket.requestId(), this) && attempt != null && !attempt.isDone()) attempt.cancel(true);
        }

        boolean current() {
            var slot = access.task(ticket.bot());
            if (slot != null && ticket.equals(slot.pending().orElse(null))) {
                if (owner.equals(access.owner(ticket.bot()))) return true;
                slot.reject(ticket);
            }
            cancel();
            return false;
        }

        void fail(String message) {
            if (!current()) return;
            access.task(ticket.bot()).reject(ticket, message);
            access.tell(ticket.bot(), message + FALLBACK);
        }

        boolean validTarget() {
            var target = input.pointed("b1");
            if (target.isEmpty() || access.originalTarget(ticket, target.get())) return true;
            fail("The original target changed or is no longer permitted. Point again.");
            return false;
        }
    }

    /** The command has already resolved the recipient and captured any original pointed target. */
    public void start(Map<BotId, Ticket> tickets, IntentInput input) {
        if (tickets.size() != 1 || input.roles().size() != 1 || input.requiresClarification())
            throw new IllegalArgumentException("Name one companion and give a clear order.");
        var ticket = tickets.values().iterator().next();
        var owner = access.owner(ticket.bot());
        var slot = access.task(ticket.bot());
        if (owner == null || slot == null || !tickets.containsKey(ticket.bot())
                || pending.containsKey(ticket.requestId()))
            throw new IllegalArgumentException("Request unavailable." + FALLBACK);
        var request = new Request(ticket, owner, input);
        if (!slot.onDiscard(ticket, request::cancel))
            throw new IllegalArgumentException("Order superseded.");
        pending.put(ticket.requestId(), request);
        request.send();
    }

    public String status(TaskSlot slot) {
        var request = slot.pending().map(t -> pending.get(t.requestId())).orElse(null);
        if (request != null) return " (" + (millis.getAsLong() - request.received) / 1000 + "s)";
        return slot.requestFailure().isEmpty() ? "" : " · " + slot.requestFailure();
    }

    /** Inspect completed stages only. A retry replaces the stage, never the input or original ticket. */
    public void tick() {
        if (pending.isEmpty()) return;
        var ready = new ArrayList<Request>(PER_TICK);
        for (var request : pending.values()) {
            if (request.attempt.isDone()) ready.add(request);
            if (ready.size() == PER_TICK) break;
        }
        for (var request : ready) {
            if (!request.current()) continue;
            var attempt = request.attempt;
            switch (attempt.state()) {
                case SUCCESS -> finish(request.ticket.requestId(), attempt.resultNow());
                case FAILED -> {
                    var problem = attempt.exceptionNow();
                    if (problem instanceof ModelClient.Failure failure && failure.retryable() && !request.retried) {
                        if (!request.validTarget()) continue;
                        request.retried = true;
                        request.send();
                    } else request.fail(ownerReason(problem));
                }
                case CANCELLED -> request.fail("Request cancelled.");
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
        if (request == null || !request.current() || !request.validTarget()) return;
        var ticket = request.ticket;
        List<Step> plan;
        try {
            plan = codec.decode(result, Map.of("b1", ticket.bot()), request.input).get(ticket.bot());
        } catch (IllegalArgumentException invalid) {
            request.fail("Invalid or unauthorized plan.");
            return;
        }
        if (plan.getFirst().action().equals("clarify")) {
            request.fail("Please clarify the order.");
            return;
        }
        request.cancel();
        access.install(ticket, plan);
    }
}
