package dev.minebot.command;

import dev.minebot.bot.BotRegistry;
import dev.minebot.model.IntentInput;
import dev.minebot.skin.SkinCatalog;
import java.text.Normalizer;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** A syntax-checked order. Selectors are still untrusted until resolved in the caller's world. */
public record Order(String operation, String selector, String setting, String value) {
    static final List<String> GROUPS = List.of("talk", "command", "bot", "config", "admin", "help");
    static final Map<String, List<String>> CHILDREN = Map.of(
            "command", List.of("follow", "wait", "return", "retreat", "mine", "deliver", "bridge", "confirm", "resume", "stop"),
            "bot", List.of("create", "join", "leave", "status", "rename", "resetname", "skin"),
            "config", List.of("model", "work"),
            "admin", List.of("limit"));
    public static final List<String> OPERATIONS = GROUPS.stream()
            .flatMap(group -> CHILDREN.getOrDefault(group, List.of(group)).stream()).toList();
    static final Set<String> SINGLE = Set.of("create", "resume", "rename", "resetname", "skin", "confirm");
    static final List<String> MODEL = List.of("setup", "status", "test", "interval", "limit", "off");
    static final List<String> WORK = List.of("preview", "confirm", "status", "off");
    static final List<String> SKIN = List.of("list", "set", "status", "reset");
    private static final Pattern ACCOUNT = Pattern.compile(
            "[A-Za-z0-9_]{1,16}|(?i:[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})");
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)(?:\\b(?:sk|rk|pk)-[A-Za-z0-9_-]{8,}|\\bBearer\\s+\\S+|(?:api[-_ ]?key|authorization|token|password)\\s*[:=])");

    public boolean targets(String name) { return BotRegistry.key(selector).equals(BotRegistry.key(name)); }
    public boolean all() { return targets("all"); }
    public boolean query() { return operation.equals("status") || operation.equals("limit") && value.isEmpty(); }
    public boolean stopping() { return operation.equals("stop") || operation.equals("leave"); }
    @Override public String toString() { return "Order[" + operation + "]"; }

    /** Remove only an in-flight creation, so any other explicit names can be checked as one batch. */
    Order withoutRegistration(String registering) {
        if (registering == null || all() || !stopping()) return this;
        String name = BotRegistry.key(registering);
        String remaining = java.util.Arrays.stream(selector.split(","))
                .filter(part -> !BotRegistry.key(part).equals(name))
                .collect(java.util.stream.Collectors.joining(","));
        return selector.equals(remaining) ? this : new Order(operation, remaining, setting, value);
    }

    public static Order parse(String tail) {
        if (tail == null || tail.codePoints().anyMatch(c -> Character.isISOControl(c)
                || Character.getType(c) == Character.SURROGATE)) throw usage("");
        if (PRIVATE.matcher(tail).find()) throw new IllegalArgumentException(
                "Keep private credentials out of chat. Use /minebot config model setup.");
        String text = tail.stripLeading();
        if (text.isEmpty()) return new Order("help", "", "", "");
        String[] words = text.stripTrailing().split(" +", 6);
        var children = CHILDREN.get(words[0]);
        int start = children == null ? 0 : 1;
        if (children != null && (words.length < 2 || !children.contains(words[1]))) throw usage("");
        String op = words[start];
        if (!OPERATIONS.contains(op)) throw usage("");
        int n = words.length - start;
        String first = n > 1 ? words[start + 1] : "";
        String next = n > 2 ? words[start + 2] : "";
        String last = n > 3 ? words[start + 3] : "";
        switch (op) {
            case "help" -> {
                if (n > 2 || n == 2 && !GROUPS.contains(first) && !OPERATIONS.contains(first)) throw usage(op);
                return new Order(op, "", "", first);
            }
            case "limit" -> {
                if (n > 3 || n >= 2 && !ACCOUNT.matcher(first).matches()) throw usage(op);
                if (n == 3 && !next.equals("reset")) range(op, next, 0, 255);
                return new Order(op, first, "", next);
            }
            case "model", "work" -> {
                if (!(op.equals("model") ? MODEL : WORK).contains(first)) throw usage(op);
                if (first.equals("limit") || first.equals("interval")) {
                    if (n != 3) throw usage(op);
                    if (first.equals("limit")) range(op, next, 1, 1000);
                    else range(op, next, 5, 60);
                } else if (n != 2) throw usage(op);
                return new Order(op, "", first, next);
            }
            case "skin" -> {
                if (!SKIN.contains(first)) throw usage(op);
                if (first.equals("list") && n == 2) return new Order(op, "", first, "");
                if (first.equals("list") || (first.equals("set") ? n != 4 || !SkinCatalog.valid(last) : n != 3))
                    throw usage(op);
                return new Order(op, target(op, next), first, last);
            }
            case "status" -> {
                String selector = n == 1 ? "all" : target(op, first);
                if (n > 3 || n == 3 && !selector.equals("all")) throw usage(op);
                if (n == 3) range(op, next, 1, 32);
                return new Order(op, selector, "", next);
            }
            case "talk" -> {
                if (n < 3) throw usage(op);
                int afterName = text.indexOf(first, op.length()) + first.length();
                String message = text.substring(afterName + 1);
                try {
                    IntentInput.talk(message);
                } catch (IllegalArgumentException invalid) {
                    throw usage("talk");
                }
                return new Order(op, target(op, first), "", message);
            }
            case "rename" -> {
                if (n != 3) throw usage(op);
                return new Order(op, target(op, first), "", target(op, next));
            }
            case "mine" -> {
                if (n != 4 || !next.equals("iron")) throw usage(op);
                range(op, last, 1, 8);
                return new Order(op, target(op, first), next, last);
            }
            case "bridge" -> {
                if (n != 3) throw usage(op);
                range(op, next, 1, 5);
                return new Order(op, target(op, first), "", next);
            }
            default -> {
                if (n != 2) throw usage(op);
                return new Order(op, target(op, first), "", "");
            }
        }
    }

    enum Syntax { CURRENT, FLAT, AI }

    /** Called only on parsed input. The emergency shortcut remains current syntax. */
    Syntax syntax(String root, String tail) {
        if (root.equals("ai")) return Syntax.AI;
        if (operation.equals("stop") && all()) return Syntax.CURRENT;
        if (operation.equals("help")) return !value.isEmpty() && !GROUPS.contains(value) ? Syntax.FLAT : Syntax.CURRENT;
        return GROUPS.contains(tail.stripLeading().split(" +", 2)[0]) ? Syntax.CURRENT : Syntax.FLAT;
    }

    /** The migration path must never turn a formerly free command into a model request. */
    public static Order legacy(String tail) {
        Envelope envelope = Envelope.parse(tail);
        String message = envelope.message();
        String[] words = message.split(" +");
        String name = target("talk", envelope.selector());
        if (PRIVATE.matcher(tail).find()) throw usage("talk");
        if (words[0].equalsIgnoreCase("attack")) throw new IllegalArgumentException(
                dev.minebot.survival.LawPolicy.NO_COMBAT);
        if (words[0].equals("skin")) target("skin", name);
        if ((words[0].equals("bridge") && words.length == 2 && words[1].matches("[0-9]+"))
                || (words[0].equals("mine") && words.length == 3 && words[1].equals("iron")))
            return parse(words[0] + " " + name + message.substring(words[0].length()));
        try {
            return switch (words[0]) {
                case "join", "leave", "status", "stop", "wait", "resume", "follow", "return", "retreat",
                        "resetname", "deliver", "confirm" -> {
                    if (words.length != 1) throw usage("talk");
                    yield parse(words[0] + " " + name);
                }
                case "rename", "bridge", "mine" ->
                        parse(words[0] + " " + name + message.substring(words[0].length()));
                case "skin" -> {
                    if (words.length == 2 && words[1].equals("list")) yield new Order("skin", name, "list", "");
                    if (words.length < 2 || words.length > 3) throw usage("skin");
                    yield parse("skin " + words[1] + " " + name + (words.length == 3 ? " " + words[2] : ""));
                }
                default -> throw usage("talk");
            };
        } catch (IllegalArgumentException unknown) {
            throw usage("talk");
        }
    }

    private static String target(String op, String raw) {
        String normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        if (!SINGLE.contains(op) && BotRegistry.key(normalized).equals("all")) return "all";
        String[] names = normalized.split(",", -1);
        if (SINGLE.contains(op) && names.length != 1) throw usage(op);
        for (String name : names) {
            if (name.isEmpty() || BotRegistry.key(name).equals("all") || name.startsWith("@") || name.codePoints()
                    .anyMatch(c -> c == '{' || c == '}' || Character.isSpaceChar(c) || Character.isWhitespace(c)
                            || Character.getType(c) == Character.FORMAT)) throw usage(op);
        }
        return normalized;
    }

    private static void range(String op, String number, int low, int high) {
        if (!number.matches("0|[1-9][0-9]{0,3}")) throw usage(op);
        int value = Integer.parseInt(number);
        if (value < low || value > high) throw usage(op);
    }

    static final class Usage extends IllegalArgumentException {
        final String topic;
        Usage(String topic) {
            super(help(topic));
            this.topic = topic;
        }
    }

    private static Usage usage(String op) { return new Usage(op); }

    public static String help(String op) {
        if (!OPERATIONS.contains(op)) return "Use /minebot help.";
        var prefix = CHILDREN.entrySet().stream().filter(e -> e.getValue().contains(op))
                .map(e -> e.getKey() + " ").findFirst().orElse("");
        return "Use /minebot " + prefix + op + switch (op) {
            case "help" -> " [group]";
            case "status" -> " [name|all [page]]";
            case "limit" -> " [player|UUID [0..255|reset]]";
            case "talk" -> " <name> <message>. Try /minebot talk Atlas Is it safe here? Model requests may cost money.";
            case "work" -> " preview|confirm|status|off";
            case "model" -> " setup|status|test|off|interval <5..60>|limit <1..1000>. A test may cost money.";
            case "skin" -> " list|status <name>|reset <name>|set <name> <skin>";
            case "rename" -> " <name> <newName>";
            case "mine" -> " <name> iron <1..8>";
            case "bridge" -> " <name> <1..5>";
            case "join" -> " MineBot or /minebot bot join <name[,name…]|all>";
            case "resume" -> " <name>. Resuming an AI task may cost money.";
            default -> SINGLE.contains(op) ? " <name>" : " <name[,name…]|all>";
        };
    }
}
