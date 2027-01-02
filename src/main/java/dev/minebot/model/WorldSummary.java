package dev.minebot.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** A value-only boundary. No live entity, absolute position, player name, item NBT or credential. */
public record WorldSummary(String goal, List<String> corrections, String question, Map<String, Role> actors,
                           List<Event> events, List<String> recent, WorkLimits limits, List<Exchange> history,
                           String interruption, List<String> notes, int contextLimit) {
    public WorldSummary(String goal, List<String> corrections, String question, Map<String, Role> actors,
                        List<Event> events, List<String> recent, WorkLimits limits, List<Exchange> history,
                        String interruption) {
        this(goal, corrections, question, actors, events, recent, limits, history, interruption, List.of(), 65536);
    }

    public WorldSummary(String goal, List<String> corrections, String question, Map<String, Role> actors,
                        List<Event> events, List<String> recent, WorkLimits limits) {
        this(goal, corrections, question, actors, events, recent, limits, List.of(), "");
    }

    /** Older words are context only. Never replay credentials, links, identifiers or commands. */
    public record Exchange(String player, String answer) {
        // Apply the same privacy checks before retaining dialogue, excerpts or explicit preferences.
        // Treat a word after a player label as a possible handle even in prose. Exempt common
        // gameplay nouns and modifiers such as "player safety" and "follow the player closely".
        private static final Pattern IDENTITY = Pattern.compile("""
                (?iux)
                (?:玩家|用户|角色|游戏|主人|好友)\\s*(?:的?名|叫|是|[:=]|[a-z0-9_])
                | 姓名|名字|昵称|我叫|叫我|账[号户]|帐号|邮箱|电话|手机|微信|住址|口令|验证码
                | (?<![a-z0-9])(?:
                      (?:user|player|owner|screen|real|display|nick|account)[\\s_-]*(?:name|id)
                    | name|uuid|xuid|uid|id|ign|qq|wechat|gamertag|account|e-?mail|phone|address|call\\s+me
                    | secret|access[\\s_-]*key|passcode|passwd
                  )(?![a-z0-9])
                | ^\\s*(?:player|user|owner)\\s+[a-z]+[.!?]?\\s*$
                | (?<![a-z0-9_])(?:player|user|owner)(?:\\s*[:=]|\\s+(?:
                      (?-i:[A-Z]) | [a-z]*[0-9_]
                    | [a-z]++\\s+(?:is|was)\\s+(?:my|our|your|their|his|her)\\b
                    | (?!(?:to|at|near|from|on|in|by|through)\\s+(?:the|a|an)\\s+[a-z])
                      (?!(?:safety|health|inventory|equipment|movement|position|status|distance
                         |can|could|should|would|must|may|will|closely|nearby)\\b)[a-z]
                  ))
                """);
        private static final Pattern LOCATION_OR_COMMAND = Pattern.compile("""
                (?iux)
                [/\\p{Cf}\\p{Zl}\\p{Zp}]
                | (?:[a-f0-9]{0,4}:){2}
                | (?<![a-z])[xyz]\\s*(?:轴|[:=])?\\s*[-+−~^]?\\s*\\p{Nd}
                | (?:坐[标標]|(?<![a-z])coord(?:inate)?s?(?![a-z]))
                  \\s*+(?:是|为|為|在|is|are|at)?[\\s:=(\\[【]*+
                  [-+−~^]?\\p{Nd}++(?:\\.\\p{Nd}++)?[\\s,、;]++[-+−~^]?\\p{Nd}
                | (?<!\\p{Nd})\\p{Nd}++(?:[^\\p{L}\\p{Nd}]++\\p{Nd}++){2}
                """);
        private static final Pattern SENSITIVE = Pattern.compile(
                "(?iu)://|www\\.|@|[a-z0-9_-][.。][a-z]{2,}|[a-z0-9_-]{24,}|\\d{7,}|(?:^|[^a-z0-9])/\\w|"
                + "(?:\\d{1,3}\\.){3}\\d{1,3}|(?:[a-f0-9]{0,4}:){3,7}[a-f0-9]{0,4}|"
                + "(?:[+−-]?\\d++(?:\\.\\d++)?[,， /]++){2}[+−-]?\\d|(?<![a-z0-9_])[xyz](?:\\s*[:=]\\s*|\\s+)[+~−-]?\\d|"
                + "(?:玩家|用户|角色)\\s*(?:名|叫|[:=]|[a-z0-9_])|昵称|姓名|我叫|账号|邮箱|电话|住址|my name is |"
                + "(?<![a-z0-9_])(?:(?:player|user|owner)(?:\\s*[:=]|\\s+(?-i:[A-Z0-9_]))|"
                + "(?:(?:player|user|owner|display|real)[_ -]?(?:name|id)|nickname|uuid|uid|id|ign|gamertag)(?![a-z0-9_])|"
                + "name\\s*[:=])|密码|密钥|秘钥|令牌|token|password|api[-_ ]?key|bearer|authorization");

        public Exchange {
            player = context(player);
            answer = context(answer);
        }

        public static String context(String text) {
            IntentInput.talk(text);
            String normalized = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC);
            if (normalized.isBlank() || SENSITIVE.matcher(normalized).find() || IDENTITY.matcher(normalized).find()
                    || LOCATION_OR_COMMAND.matcher(normalized).find()) return "[redacted]";
            return text;
        }

        JsonObject json() {
            var entry = new JsonObject();
            entry.addProperty("player", player);
            entry.addProperty("answer", answer);
            return entry;
        }
    }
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
                       int delivered, int remaining, String activeGoal) {
        public Role(Actor actor, String action, String phase, int broken, int placed, int collected,
                    int delivered, int remaining) {
            this(actor, action, phase, broken, placed, collected, delivered, remaining, "");
        }
        public Role {
            if (!activeGoal.isEmpty()) activeGoal = Exchange.context(activeGoal);
            if (!Set.of("", "follow", "retreat", "return", "return_to_owner", "deliver", "hold",
                    "mine_iron", "bridge").contains(action)
                    || !Set.of("idle", "running", "supplies", "blocked", "done", "failed", "cancelled").contains(phase))
                throw new IllegalArgumentException("Invalid local progress.");
        }
    }

    public WorldSummary {
        IntentInput.talk(goal);
        corrections = corrections.stream().map(Exchange::context).toList();
        if (!question.isEmpty()) IntentInput.talk(question);
        if (actors.isEmpty() || actors.size() > 255 || actors.keySet().stream().anyMatch(id ->
                !id.matches("b[1-9][0-9]{0,2}") || Integer.parseInt(id.substring(1)) > 255))
            throw new IllegalArgumentException("Invalid role set.");
        actors = Collections.unmodifiableMap(new LinkedHashMap<>(actors));
        events = List.copyOf(events);
        recent = List.copyOf(recent.subList(Math.max(0, recent.size() - 4), recent.size()));
        history = List.copyOf(history);
        notes = notes.stream().map(Exchange::context).toList();
        if (contextLimit < 8192 || contextLimit > 65536) throw new IllegalArgumentException("Invalid context limit.");
        if (!Set.of("", "question", "replacement", "withdrawal").contains(interruption)) throw new IllegalArgumentException();
        if (recent.stream().anyMatch(s -> !s.matches("[a-z_]{1,32}"))) throw new IllegalArgumentException();
    }

    /** Worker-only compression. Equal observations share a group, never omit a tail of the roster. */
    public String json() {
        return json(0, 0);
    }

    String json(int firstTurn, int firstNote) {
        var doc = new JsonObject();
        doc.addProperty("goal", goal);
        if (!interruption.isEmpty()) doc.addProperty("interruption", interruption);
        if (firstNote < notes.size()) doc.add("notes", strings(notes.subList(firstNote, notes.size())));
        if (firstTurn < history.size()) {
            var turns = new JsonArray();
            for (int i = firstTurn; i < history.size(); i++) turns.add(history.get(i).json());
            doc.add("history", turns);
        }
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
            if (!role.activeGoal().isEmpty()) group.addProperty("activeGoal", role.activeGoal());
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
