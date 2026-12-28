package dev.minebot.model;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import dev.minebot.bot.BotId;
import dev.minebot.task.Step;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Locale;

/** Decode data only. Installation still requires a current server ticket and the original target lock. */
public final class PlanCodec {
    private static final List<Step> CLARIFY = List.of(new Step("clarify", "self", 0));

    /** Decode the new dialogue protocol on the worker. Reject extra/duplicate fields before expansion. */
    public AgentDecision decision(String json, Set<String> roles) {
        if (json == null || json.length() > 32_768 || roles == null || roles.size() > 255) throw invalid();
        try (var reader = new JsonReader(new StringReader(json))) {
            reader.setStrictness(Strictness.STRICT);
            reader.beginObject();
            AgentDecision.Kind kind = null;
            String message = null;
            Map<String, List<Step>> plans = null;
            int total = 0;
            while (reader.hasNext()) {
                switch (reader.nextName()) {
                    case "decision" -> {
                        if (kind != null || reader.peek() != JsonToken.STRING) throw invalid();
                        String key = reader.nextString();
                        if (!key.matches("[a-z]{3,8}")) throw invalid();
                        kind = AgentDecision.Kind.valueOf(key.toUpperCase(Locale.ROOT));
                    }
                    case "message" -> {
                        if (message != null || reader.peek() != JsonToken.STRING) throw invalid();
                        message = reader.nextString();
                        if (message.isBlank() || message.length() > 256 || message.codePoints().anyMatch(c ->
                                Character.isISOControl(c) || Character.getType(c) == Character.SURROGATE
                                        || Character.getType(c) == Character.FORMAT || c == 0xa7))
                            throw invalid();
                    }
                    case "plans" -> {
                        if (plans != null || roles.isEmpty()) throw invalid();
                        plans = readPlans(reader, roles);
                    }
                    case "total" -> {
                        if (total != 0 || reader.peek() != JsonToken.NUMBER) throw invalid();
                        String digits = reader.nextString();
                        if (!digits.matches("[1-8]")) throw invalid();
                        total = Integer.parseInt(digits);
                    }
                    default -> throw invalid();
                }
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT || kind == null) throw invalid();
            if ((kind == AgentDecision.Kind.PLAN) != (plans != null) || total != 0 && plans == null)
                throw invalid();
            if ((kind == AgentDecision.Kind.REPLY || kind == AgentDecision.Kind.ASK) && message == null)
                throw invalid();
            return new AgentDecision(kind, message == null ? "" : message, plans == null ? Map.of() : plans, total);
        } catch (IOException | IllegalStateException | IllegalArgumentException ex) {
            throw invalid();
        }
    }

    private static Map<String, List<Step>> readPlans(JsonReader reader, Set<String> roles) throws IOException {
        reader.beginObject();
        var result = new HashMap<String, List<Step>>();
        while (reader.hasNext()) {
            String role = reader.nextName();
            if (!roles.contains(role) && !"all".equals(role) || result.containsKey(role)) throw invalid();
            var steps = readPlan(reader);
            boolean work = false, delivery = false;
            for (int i = 0; i < steps.size(); ++i) {
                var step = steps.get(i);
                boolean last = i == steps.size() - 1;
                int n = step.count();
                boolean valid = switch (step.action()) {
                    case "follow", "retreat" -> last && step.target().equals("owner") && n == 0;
                    case "return_to_owner" -> step.target().equals("owner") && n == 0;
                    case "hold" -> step.target().equals("self") && n >= 1 && n <= 10;
                    case "deliver" -> !delivery && step.target().equals("owner") && n == 0;
                    case "mine_iron" -> !work && !delivery && step.target().equals("ore_A") && n >= 1 && n <= 8;
                    case "bridge" -> !work && last && step.target().equals("edge_A") && n >= 1 && n <= 5;
                    default -> false;
                };
                if (!valid) throw invalid();
                work |= step.action().equals("mine_iron") || step.action().equals("bridge");
                delivery |= step.action().equals("deliver");
            }
            result.put(role, steps);
        }
        reader.endObject();
        var shared = result.remove("all");
        if (shared != null) for (var role : roles) result.putIfAbsent(role, shared);
        if (!result.keySet().equals(roles)) throw invalid();
        return result;
    }

    public Map<BotId, List<Step>> decode(String json, Map<String, BotId> allowed, IntentInput input) {
        if (json == null || input == null || allowed == null || !input.roles().keySet().equals(allowed.keySet()))
            throw invalid();
        var result = new HashMap<BotId, List<Step>>();
        try (var reader = new JsonReader(new StringReader(json))) {
            reader.setStrictness(Strictness.STRICT);
            reader.beginObject();
            if (!reader.nextName().equals("plans")) throw invalid();
            reader.beginObject();
            while (reader.hasNext()) {
                String role = reader.nextName();
                BotId id = allowed.get(role);
                if (id == null || id.value() == null || result.containsKey(id)) throw invalid();
                var steps = readPlan(reader);
                // Compare the whole ordered plan to the server's allowlist, including targets and counts.
                if (!steps.equals(CLARIFY) && !input.authorizes(role, steps)) throw invalid();
                result.put(id, steps);
            }
            reader.endObject();
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT || result.size() != allowed.size()) throw invalid();
            return Map.copyOf(result);
        } catch (IOException | IllegalStateException ex) {
            throw invalid();
        }
    }

    private static List<Step> readPlan(JsonReader reader) throws IOException {
        reader.beginArray();
        var steps = new ArrayList<Step>();
        while (reader.hasNext()) {
            if (steps.size() == 3) throw invalid();
            reader.beginObject();
            String action = null;
            String target = null;
            int count = -1;
            while (reader.hasNext()) {
                switch (reader.nextName()) {
                    case "action" -> {
                        if (action != null || reader.peek() != JsonToken.STRING) throw invalid();
                        action = reader.nextString();
                    }
                    case "target" -> {
                        if (target != null || reader.peek() != JsonToken.STRING) throw invalid();
                        target = reader.nextString();
                    }
                    case "count" -> {
                        if (count != -1 || reader.peek() != JsonToken.NUMBER) throw invalid();
                        String digits = reader.nextString();
                        if (!digits.matches("[0-9]|10")) throw invalid();
                        count = Integer.parseInt(digits);
                    }
                    default -> throw invalid();
                }
            }
            reader.endObject();
            if (action == null || target == null || count == -1) throw invalid();
            steps.add(new Step(action, target, count));
        }
        reader.endArray();
        if (steps.isEmpty()) throw invalid();
        return List.copyOf(steps);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid or unauthorized plan. Please use a fixed command.");
    }
}
