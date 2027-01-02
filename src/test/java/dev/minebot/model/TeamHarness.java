package dev.minebot.model;

import dev.minebot.bot.BotId;
import dev.minebot.metrics.RunStats;
import dev.minebot.task.Step;
import dev.minebot.task.TaskSlot;
import dev.minebot.task.Ticket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Controlled provider and session lifetimes for server-thread dispatch tests. */
public final class TeamHarness implements PendingRequests.Access {
    public record Attempt(UUID id, IntentInput input, CompletableFuture<String> reply) {
        // Simulate a refused connection. An HTTP 5xx may already have incurred a charge.
        public void unavailable() { reply.completeExceptionally(new ModelClient.Failure(ModelClient.Kind.CONNECTION)); }
    }
    public final RunStats stats = new RunStats();
    public long now;
    public int lifetimeMs;
    public final PendingRequests requests = new PendingRequests(this, () -> now, stats);
    public final List<Attempt> attempts = new ArrayList<>();
    public final List<Ticket> installs = new ArrayList<>();
    public final Map<BotId, TaskSlot> slots = new HashMap<>();
    public final Map<BotId, UUID> owners = new HashMap<>();
    public final Map<String, BotId> names = new HashMap<>();
    public boolean original = true;
    public Runnable afterInstall = () -> {};

    @Override public int lifetimeMs() { return lifetimeMs; }
    @Override public UUID owner(BotId id) { return owners.get(id); }
    @Override public List<BotId> resolve(UUID owner, String selector) {
        return java.util.Arrays.stream(selector.split(",")).map(names::get).toList();
    }
    @Override public TaskSlot task(BotId id) { return slots.get(id); }
    @Override public boolean originalTarget(Ticket ticket, Step pointed) { return original; }
    @Override public void tell(BotId id, String message) {}

    @Override public CompletableFuture<String> submit(UUID owner, UUID request, IntentInput input) {
        var reply = new CompletableFuture<String>();
        attempts.add(new Attempt(request, input, reply));
        return reply;
    }

    @Override public boolean install(Ticket ticket, List<Step> plan) {
        installs.add(ticket);
        if (!task(ticket.bot()).accept(ticket, plan)) throw new AssertionError("Stale installation");
        afterInstall.run();
        return true;
    }
}
