package dev.minebot.model;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** World-free transport boundary. The server polls completions and alone can apply a decision. */
public interface AgentTransport {
    default String contextKey() { return "0".repeat(64); }
    default int contextCapacity() { return 65536; }
    default boolean sensitive(String text) { return false; }
    boolean allowed(UUID owner);
    boolean available();
    boolean exhausted();
    CompletableFuture<AgentDecision> decide(UUID owner, UUID request, WorldSummary summary);
}
