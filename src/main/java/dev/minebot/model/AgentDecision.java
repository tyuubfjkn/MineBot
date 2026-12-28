package dev.minebot.model;

import dev.minebot.task.Step;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** An untrusted choice of typed skills. Counts and real targets are resolved locally at installation. */
public record AgentDecision(Kind kind, String message, Map<String, List<Step>> plans, int total) {
    public enum Kind { REPLY, ASK, PLAN, CONTINUE, FINISH }

    public AgentDecision {
        var copy = new LinkedHashMap<String, List<Step>>();
        plans.forEach((id, steps) -> copy.put(id, List.copyOf(steps)));
        plans = Map.copyOf(copy);
    }
}
