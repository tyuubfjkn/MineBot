package dev.minebot.model;

import com.google.gson.JsonParser;
import dev.minebot.bot.BotId;
import dev.minebot.metrics.RunStats;
import dev.minebot.task.AgentRun;
import dev.minebot.task.AgentRun.Phase;
import dev.minebot.task.AgentRun.Progress;
import dev.minebot.task.Step;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Simulated actor state, real scheduler, summary compression and decision expansion. */
class ScaleSimulationTest implements AgentRun.Access, AgentTransport {
    private static final UUID OWNER = new UUID(1, 0);
    private static final List<BotId> TEAM = IntStream.rangeClosed(1, 255)
            .mapToObj(n -> new BotId(new UUID(2, n))).toList();
    private static final String FOLLOW = """
            {"decision":"plan","plans":{"all":[{"action":"follow","target":"owner","count":0}]}}""";
    private final RunStats stats = new RunStats();
    private final AgentRun agent = new AgentRun(this, () -> this, stats);
    private final Map<BotId, UUID> captured = new HashMap<>();
    private final Set<BotId> following = new HashSet<>();
    private final List<WorldSummary> sent = new ArrayList<>();
    private CompletableFuture<AgentDecision> response;

    @Test void sharedSummaryAndStopIncludeEveryActorEvenWithAnOutstandingReply() {
        agent.talk(OWNER, TEAM, "Follow me.");
        assertEquals(1, sent.size());
        assertEquals(Set.copyOf(TEAM), captured.keySet());
        assertTrue(response.complete(new PlanCodec().decision(FOLLOW, sent.getFirst().actors().keySet())));
        agent.tick();
        assertEquals(Set.copyOf(TEAM), following);
        for (var id : TEAM) assertFalse(agent.suspended(id));

        for (var id : TEAM) agent.event(id, WorldSummary.Event.HOSTILE_NEARBY);
        agent.tick();
        assertEquals(2, sent.size());
        var update = sent.getLast();
        assertEquals(List.of(WorldSummary.Event.HOSTILE_NEARBY), update.events());
        assertTrue(update.actors().values().stream().allMatch(role -> role.action().equals("follow")));
        // A single slow reply spans multiple check-ins and a second burst of notifications.
        for (var id : TEAM) agent.event(id, WorldSummary.Event.DAMAGED);
        for (int i = 0; i < 420; i++) agent.tick();
        assertEquals(2, sent.size());
        assertEquals(1, stats.snapshot().requests().pending());
        agent.cancelAll();
        assertTrue(response.isCancelled());
        assertFalse(response.complete(new PlanCodec().decision(FOLLOW, update.actors().keySet())));
        for (int i = 0; i < 420; i++) agent.tick();
        assertEquals(2, sent.size());
        assertTrue(captured.isEmpty() && following.isEmpty());
        for (var id : TEAM) assertEquals("", agent.status(id));
        var requests = stats.snapshot().requests();
        assertEquals(1, requests.successes());
        assertEquals(1, requests.cancellations());
        assertEquals(0, requests.pending());
    }

    @Override public boolean allowed(UUID owner) { return OWNER.equals(owner); }
    @Override public boolean available() { return true; }
    @Override public boolean exhausted() { return false; }
    @Override public CompletableFuture<AgentDecision> decide(UUID owner, UUID request, WorldSummary summary) {
        assertEquals(OWNER, owner);
        assertTrue(response == null || response.isDone(), "Concurrent group request");
        assertEquals(TEAM.size(), summary.actors().size());
        var ids = new HashSet<String>();
        var groups = JsonParser.parseString(summary.json()).getAsJsonObject().getAsJsonArray("actors");
        for (var group : groups)
            for (var id : group.getAsJsonObject().getAsJsonArray("ids")) assertTrue(ids.add(id.getAsString()));
        assertEquals(summary.actors().keySet(), ids);
        assertTrue(ids.contains("b255"));
        sent.add(summary);
        response = new CompletableFuture<>();
        return response;
    }

    @Override public boolean valid(UUID owner, BotId id) { return allowed(owner) && TEAM.contains(id); }
    @Override public void capture(UUID run, UUID owner, BotId id) { assertNull(captured.put(id, run)); }
    @Override public WorldSummary.Actor observe(UUID run, BotId id) {
        assertEquals(run, captured.get(id));
        return new WorldSummary.Actor(20, 20, true, 0, id.equals(TEAM.getLast()) ? 9 : 6, true, 0, 0, List.of());
    }
    @Override public Progress progress(UUID run, BotId id) {
        assertEquals(run, captured.get(id));
        return following.contains(id) ? new Progress(1, Phase.RUNNING, "follow", 0, 0, 0, 0) : Progress.idle();
    }
    @Override public AgentRun.FixedOrder suspend(BotId id) { assertFalse(following.contains(id)); return null; }
    @Override public boolean resume(UUID run, BotId id) { return fail("Unexpected resume"); }
    @Override public boolean install(UUID run, UUID owner, Map<BotId, List<Step>> plans) {
        assertEquals(OWNER, owner);
        assertEquals(Set.copyOf(TEAM), plans.keySet());
        plans.forEach((id, plan) -> {
            assertEquals(run, captured.get(id));
            assertEquals(List.of(new Step("follow", "owner", 0)), plan);
            assertTrue(following.add(id), "Duplicate installation");
        });
        return true;
    }
    @Override public void release(UUID run, BotId id) {
        assertTrue(captured.remove(id, run));
        assertTrue(following.remove(id));
    }
    @Override public void tell(UUID owner, String text) { fail(text); }
}
