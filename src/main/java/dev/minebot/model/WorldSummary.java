package dev.minebot.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** A value-only boundary. No live entity, absolute position, player name, item NBT or credential. */
public record WorldSummary(String goal, List<String> corrections, String question, Map<String, Role> actors,
                           List<Event> events, List<String> recent, WorkLimits limits) {
    public enum Event {
        DAMAGED, HOSTILE_NEARBY, PLAYER_ABOVE_TARGET, DANGER, PATH_BLOCKED, TARGET_CHANGED,
        WORK_REVOKED, STEP_COMPLETE, MINING_PAUSED, SUPPLIES_READY
    }

    public record Actor(int hp, int food, boolean pickaxe, int cobblestone, int ownerDistance,
                        boolean sameDimension, int iron, int bridge, List<Event> dangers) {
        public Actor {
            dangers = dangers.stream().distinct().limit(8).toList();
            if (iron < 0 || iron > 8 || bridge < 0 || bridge > 5) throw new IllegalArgumentException();
        }
    }

    public record Role(Actor actor, String action, String phase, int broken, int placed, int collected,
                       int delivered, int remaining) {
        public Role {
            if (!Set.of("", "follow", "retreat", "return", "return_to_owner", "deliver", "hold",
                    "mine_iron", "bridge").contains(action)
                    || !Set.of("idle", "running", "supplies", "blocked", "done", "failed", "cancelled").contains(phase))
                throw new IllegalArgumentException("Invalid local progress.");
        }
    }

    public WorldSummary {
        IntentInput.talk(goal);
        corrections = List.copyOf(corrections);
        corrections.forEach(IntentInput::talk);
        if (!question.isEmpty()) IntentInput.talk(question);
        if (actors.isEmpty() || actors.size() > 255 || actors.keySet().stream().anyMatch(id ->
                !id.matches("b[1-9][0-9]{0,2}") || Integer.parseInt(id.substring(1)) > 255))
            throw new IllegalArgumentException("Invalid role set.");
        actors = Collections.unmodifiableMap(new LinkedHashMap<>(actors));
        events = List.copyOf(events);
        recent = List.copyOf(recent.subList(Math.max(0, recent.size() - 4), recent.size()));
        if (recent.stream().anyMatch(s -> !s.matches("[a-z_]{1,32}"))) throw new IllegalArgumentException();
    }

    /** Worker-only compression. Equal observations share a group, never omit a tail of the roster. */
    public String json() {
        var doc = new JsonObject();
        doc.addProperty("goal", goal);
        if (!corrections.isEmpty()) doc.add(question.isEmpty() ? "priorMessages" : "updates", strings(corrections));
        if (!question.isEmpty()) doc.addProperty("lastQuestion", question);
        doc.addProperty("maxIron", limits.iron());
        doc.addProperty("maxBridge", limits.bridge());
        doc.addProperty("defaultQuantity", limits.defaulted());
        doc.add("events", strings(events.stream().map(e -> e.name().toLowerCase(Locale.ROOT)).toList()));
        doc.add("recent", strings(recent));
        var groups = new LinkedHashMap<Role, JsonArray>();
        actors.forEach((id, role) -> groups.computeIfAbsent(role, ignored -> new JsonArray()).add(id));
        var grouped = new JsonArray();
        groups.forEach((role, ids) -> {
            var actor = role.actor();
            var group = new JsonObject();
            group.add("ids", ids);
            group.addProperty("hp", actor.hp());
            group.addProperty("food", actor.food());
            group.addProperty("pickaxe", actor.pickaxe());
            group.addProperty("cobblestone", actor.cobblestone());
            group.addProperty("sameDimension", actor.sameDimension());
            group.addProperty("ownerDistance", actor.sameDimension() ? actor.ownerDistance() : -1);
            group.addProperty("phase", role.phase());
            group.addProperty("action", role.action());
            group.addProperty("broken", role.broken());
            group.addProperty("placed", role.placed());
            group.addProperty("collected", role.collected());
            group.addProperty("delivered", role.delivered());
            group.addProperty("remaining", role.remaining());
            group.add("dangers", strings(actor.dangers().stream().map(d -> d.name().toLowerCase(Locale.ROOT)).toList()));
            if (actor.iron() > 0 && limits.iron() > 0)
                group.addProperty("ore_A", Math.min(actor.iron(), role.remaining()));
            if (actor.bridge() > 0 && limits.bridge() > 0)
                group.addProperty("edge_A", Math.min(actor.bridge(), role.remaining()));
            grouped.add(group);
        });
        doc.add("actors", grouped);
        return doc.toString();
    }

    private static JsonArray strings(List<String> strings) {
        var array = new JsonArray();
        strings.forEach(array::add);
        return array;
    }
}
