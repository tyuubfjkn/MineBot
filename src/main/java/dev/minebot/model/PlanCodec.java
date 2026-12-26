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

/** Decode data only. Installation still requires a current server ticket and the original target lock. */
public final class PlanCodec {
    private static final List<Step> CLARIFY = List.of(new Step("clarify", "self", 0));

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
                        if (!digits.matches("[0-8]")) throw invalid();
                        count = digits.charAt(0) - '0';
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
