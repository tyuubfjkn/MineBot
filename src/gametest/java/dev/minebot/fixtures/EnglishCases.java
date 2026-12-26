package dev.minebot.fixtures;

import dev.minebot.model.IntentInput;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** In-process provider for one synthetic owner in the exclusive English trip environment. */
public final class EnglishCases {
    public static final String ORDER = "Mine three blocks from this iron vein, then come back and give me the drops.";
    private static final String PLAN = """
            {"plans":{"b1":[{"action":"mine_iron","target":"pointed","count":3},
                           {"action":"return_to_owner","target":"owner","count":0},
                           {"action":"deliver","target":"owner","count":0}]}}""";
    private static EnglishCases active;
    private final UUID owner;
    private CompletableFuture<String> reply;
    private int calls;

    public EnglishCases(UUID owner) {
        this.owner = owner;
        active = this;
    }

    public static EnglishCases forOwner(UUID owner) {
        return active != null && active.owner.equals(owner) ? active : null;
    }

    public CompletableFuture<String> submit(IntentInput input) {
        if (!ORDER.equals(input.modelMessage()) || !input.roles().keySet().equals(Set.of("b1")))
            throw new AssertionError("Unexpected model text or recipient");
        calls++;
        reply = new CompletableFuture<>();
        return reply;
    }

    public int calls() { return calls; }
    public boolean reply() { return reply.complete(PLAN); }
    public void close() { active = null; }
}
