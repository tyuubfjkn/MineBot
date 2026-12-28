package dev.minebot.fixtures;

import dev.minebot.model.AgentDecision;
import dev.minebot.model.PlanCodec;
import dev.minebot.model.WorldSummary;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** In-process provider for one synthetic owner in the exclusive English trip environment. */
public final class EnglishCases {
    public static final String ORDER = "Mine three blocks from this iron vein, then come back and give me the drops.";
    private static final String PLAN = """
            {"decision":"plan","total":3,"plans":{"b1":[{"action":"mine_iron","target":"ore_A","count":3},
                           {"action":"return_to_owner","target":"owner","count":0},
                           {"action":"deliver","target":"owner","count":0}]}}""";
    private static EnglishCases active;
    private final UUID owner;
    private final PlanCodec codec = new PlanCodec();
    private CompletableFuture<AgentDecision> reply;
    private int calls, trips, completions;

    public EnglishCases(UUID owner) {
        this.owner = owner;
        active = this;
    }

    public static EnglishCases forOwner(UUID owner) {
        return active != null && active.owner.equals(owner) ? active : null;
    }

    public static boolean enrolled() { return active != null; }

    public CompletableFuture<AgentDecision> decide(WorldSummary input) {
        if (!ORDER.equals(input.goal()) || !input.actors().keySet().equals(Set.of("b1")))
            throw new AssertionError("Unexpected model text or recipient");
        calls++;
        var role = input.actors().get("b1");
        if (role.phase().equals("idle")) {
            if (reply != null && !reply.isDone()) throw new AssertionError("Concurrent request for one task");
            if (!role.actor().pickaxe() || role.actor().iron() != 3 || role.remaining() != 3)
                throw new AssertionError("Missing initial target/tool observation " + role);
            trips++;
            reply = new CompletableFuture<>();
            return reply;
        }
        if (role.phase().equals("done")) {
            if (role.broken() != 3 || role.collected() != 3 || role.delivered() != 3 || role.remaining() != 0)
                throw new AssertionError("Unverified trip progress " + role);
            completions++;
            return CompletableFuture.completedFuture(codec.decision("{\"decision\":\"finish\"}", Set.of("b1")));
        }
        if (!role.phase().equals("running")) throw new AssertionError("Unexpected trip state " + role);
        return CompletableFuture.completedFuture(codec.decision("{\"decision\":\"continue\"}", Set.of("b1")));
    }

    public int calls() { return calls; }
    public int trips() { return trips; }
    public int completions() { return completions; }
    public boolean reply() { return reply.complete(codec.decision(PLAN, Set.of("b1"))); }
    public void close() { active = null; }
}
