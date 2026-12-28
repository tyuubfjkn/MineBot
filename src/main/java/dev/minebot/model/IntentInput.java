package dev.minebot.model;

import dev.minebot.command.Envelope;
import dev.minebot.task.Step;
import dev.minebot.world.Observation;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** Free text admission for talk. Legacy envelope parsing is only used by the old ticket API. */
public final class IntentInput {
    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?iu)(?:\\b(?:bearer\\s+|sk[-_][\\w-]{8,}|AIza[\\w-]{20,}|gh[pousr]_[\\w-]{12,})"
                    + "|(?:api[-_ ]?key|token|password|密钥|秘钥|密码|authorization)\\s*[:=： ]"
                    + "|https?://[^\\s/]+@|-----BEGIN [^\\n]*PRIVATE KEY-----)");

    /** Preserve the exact text. Never expand a selector, command or credential in the body. */
    public static String talk(String text) {
        if (text == null || text.isBlank() || text.length() > 4096 || text.codePoints().anyMatch(c ->
                Character.isISOControl(c) || Character.getType(c) == Character.SURROGATE)
                || CREDENTIAL.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).find())
            throw new IllegalArgumentException("Use a short message without credentials or control characters.");
        return text;
    }

    private static final List<String> NUMBERS = List.of("one", "two", "three", "four", "five", "six", "seven", "eight");
    private static final String NUMBER = "([1-8]|" + String.join("|", NUMBERS) + ")";
    private static final Pattern IRON = Pattern.compile("(?:mine|dig out|extract) " + NUMBER
            + " (?:blocks? (?:from|of) (?:this iron vein|the iron vein i'm pointing at)"
            + "|blocks? of iron ore|iron ore(?: blocks?)?)(?: here)?");
    private static final Pattern BRIDGE = Pattern.compile("(?:build|make|preview|plan) (?:a )?" + NUMBER
            + "[- ]block (?:cobblestone )?bridge(?: here)?");
    private static final Pattern LENGTH = Pattern.compile("(?:bridge|(?:build|make|preview|plan) a bridge) "
            + NUMBER + " blocks?(?: long| here)?");

    // A time expression might be an alias or a restriction on the order. Recognize families of
    // calendar words and recurring units, without treating every name ending in "ly" as an adverb.
    private static final Pattern TIME_WORD = Pattern.compile("""
            (?:each|every|per|last|next|this|bi|semi|tri)?
            (?:
                (?:mon(?:day)?|tue(?:s|sday)?|wed(?:nesday)?|thu(?:r|rs|rsday)?|fri(?:day)?|sat(?:urday)?|sun(?:day)?)s?
              | (?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?
                  |sep(?:t|tember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)(?:s|[0-9]{1,2}(?:st|nd|rd|th)?)?
              | (?:second|minute|hour|day|night|week|fortnight|month|quarter|year|decade|weekday|weekend)(?:s|ly)?
              | (?:morning|afternoon|evening|noon|midnight|dawn|dusk|sunset|sunrise|daybreak|nightfall
                  |spring|summer|autumn|fall|winter|season)s?
              | daily|annually|seasonally
              | [0-9]+(?:st|nd|rd|th|am|pm|utc|[smhdwy]|(?:sec|min|hr|hour|day|week|month|year)s?)
            )
            """, Pattern.COMMENTS);

    private final transient String message;
    private final transient Map<String, String> roles;
    private final transient Map<String, List<Step>> permissions;
    private final String modelMessage;

    private IntentInput(String message, Map<String, String> roles,
                        Map<String, List<Step>> permissions, String modelMessage) {
        this.message = message;
        this.roles = Collections.unmodifiableMap(roles);
        this.permissions = Map.copyOf(permissions);
        this.modelMessage = modelMessage;
    }

    /**
     * Resolve permissions and expand "all" to the selected display names before calling.
     * Observation has no pointed target evidence. Keep terrain, identities and live locks server-side.
     */
    public static IntentInput from(Envelope command, Observation snapshot) {
        return from(command);
    }

    public static IntentInput from(Envelope command) {
        var names = new LinkedHashMap<String, String>();
        var roles = new LinkedHashMap<String, String>();
        for (String name : command.selector().split(",", -1)) {
            String key = key(name);
            if (key.isBlank() || key.equals("all")) throw new IllegalArgumentException("Name the selected companions.");
            if (names.containsKey(key)) continue;
            String role = "b" + (roles.size() + 1);
            names.put(key, role);
            roles.put(role, name);
        }

        String body = command.message();
        // Preserve the player's exact text, replacing only a leading name on each assignment.
        String[] parts = body.splitWithDelimiters("(?<=[.!?]) +", -1);
        int sentenceCount = (parts.length + 1) / 2;
        var permissions = new LinkedHashMap<String, List<Step>>();
        var masked = new StringBuilder();
        for (int i = 0; i < parts.length; i += 2) {
            if (i > 0) masked.append(parts[i - 1]);
            String sentence = parts[i];
            int comma = sentence.indexOf(',');
            String prefix = comma > 0 ? key(sentence.substring(0, comma)) : "";
            String role = names.get(prefix);
            if (role == null) {
                masked.append(sentence);
                if (sentenceCount != 1) continue;
                var plan = parse(sentence);
                // No implicit splitting or multiplication of a quantity across recipients.
                if (roles.size() == 1 || plan.stream().noneMatch(IntentInput::pointedStep))
                    roles.keySet().forEach(id -> permissions.put(id, plan));
            } else {
                masked.append(role).append(sentence.substring(comma));
                if (ambiguousName(prefix)) continue;
                permissions.put(role, parse(sentence.substring(comma + 1).strip()));
            }
        }
        if (permissions.size() != roles.size() || (sentenceCount > 1 && sentenceCount != roles.size())
                || permissions.values().stream().anyMatch(List::isEmpty)) permissions.clear();
        return new IntentInput(body, roles, permissions, masked.toString());
    }

    private static String key(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    private static boolean ambiguousName(String prefix) {
        // A matching alias alone is insufficient evidence that a qualifier was a vocative.
        // Check whole words, including punctuation-separated forms, without matching e.g. "No" in "Nova".
        if (prefix.replace(".", "").matches("[0-9]+(?:[:/-][0-9]+)*(?:am|pm|utc|z)?")) return true;
        for (String word : prefix.replace('’', '\'').split("[^\\p{L}\\p{N}']+")) {
            if (word.endsWith("n't") || TIME_WORD.matcher(word).matches()) return true;
            switch (word) {
                case "no", "not", "never", "dont", "avoid", "wait", "stop", "cancel", "why", "what", "how",
                        "if", "unless", "when", "whenever", "otherwise", "else", "only", "once", "provided",
                        "providing", "assuming", "suppose", "supposing", "whether", "while", "depending",
                        "maybe", "perhaps", "possibly", "probably", "hopefully", "potentially", "optionally",
                        "might", "may", "could", "would", "should", "unsure", "uncertain", "tentatively",
                        "until", "till", "after", "before", "then", "next", "later", "soon", "afterward",
                        "afterwards", "eventually", "finally", "shortly", "meanwhile", "subsequently",
                        "today", "tonight", "tomorrow", "yesterday", "someday", "sometime", "sometimes",
                        "twice", "thrice", "again", "always", "often", "usually", "rarely", "seldom",
                        "frequently", "infrequently", "regularly", "periodically", "occasionally", "repeatedly",
                        "continuously", "constantly", "intermittently", "sporadically" -> { return true; }
            }
        }
        return false;
    }

    public String message() { return message; }
    public String modelMessage() { return modelMessage; }
    public Map<String, String> roles() { return roles; }
    public boolean requiresClarification() { return permissions.isEmpty(); }

    /** Server-side prerequisites use the same immutable steps as the reply allowlist. */
    public List<Step> authorizedSteps(String role) {
        return permissions.getOrDefault(role, List.of());
    }

    /** Only one explicit self-directed instruction can bypass the model. */
    public Optional<Step> local(String role) {
        var plan = authorizedSteps(role);
        return plan.size() == 1 && plan.getFirst().target().equals("self")
                ? Optional.of(plan.getFirst()) : Optional.empty();
    }

    /** Select the server lock type and requested count at intake, before waiting for a reply. */
    public Optional<Step> pointed(String role) {
        return authorizedSteps(role).stream().filter(IntentInput::pointedStep).findFirst();
    }

    private static boolean pointedStep(Step step) { return step.target().equals("pointed"); }

    boolean authorizes(String role, List<Step> steps) {
        return steps.equals(permissions.get(role));
    }

    // Only complete phrases can grant permissions. A qualifier, condition, question or unknown clause
    // cannot be stripped off to obtain an imperative. Counts are captured alongside their object.
    private static List<Step> parse(String sentence) {
        String text = sentence.toLowerCase(Locale.ROOT).replace('’', '\'').replaceAll(" +", " ");
        if (text.matches("why (?:did you stop|can't you get through)\\??"))
            return List.of(new Step("explain", "self", 0));
        text = text.replaceFirst("[.!]$", "").replaceFirst("^please ", "").replaceFirst(",? please$", "");
        String[] clauses = text.split(",? (?:and then|then|and) ", -1);
        if (clauses.length > 3) return List.of();
        var plan = new ArrayList<Step>();
        boolean pointed = false;
        boolean delivery = false;
        for (String clause : clauses) {
            Step step = action(clause);
            if (step == null) return List.of();
            boolean last = plan.size() + 1 == clauses.length;
            switch (step.action()) {
                case "stop", "wait" -> {
                    // Holds are immediate local commands, never deferred steps in a runner plan.
                    if (clauses.length != 1) return List.of();
                }
                case "follow", "retreat" -> {
                    if (!last) return List.of();
                }
                case "mine_iron", "bridge_preview" -> {
                    if (pointed || delivery || !last && step.action().equals("bridge_preview")) return List.of();
                    pointed = true;
                }
                case "deliver" -> {
                    if (delivery) return List.of();
                    delivery = true;
                }
            }
            plan.add(step);
        }
        return List.copyOf(plan);
    }

    private static Step action(String phrase) {
        return switch (phrase) {
            case "follow me", "follow me closely", "keep following me", "stay close to me", "come with me", "stay behind me" ->
                    new Step("follow", "owner", 0);
            case "retreat", "retreat with me", "fall back", "fall back with me", "pull back with me" ->
                    new Step("retreat", "owner", 0);
            case "come back", "come back to me", "return to me", "come to me" ->
                    new Step("return_to_owner", "owner", 0);
            case "give me the drops", "deliver the drops to me", "bring me the drops" ->
                    new Step("deliver", "owner", 0);
            case "stop", "stop now" -> new Step("stop", "self", 0);
            case "wait", "wait here", "stay here" -> new Step("wait", "self", 0);
            case "mine the iron block i'm pointing at", "mine the iron ore block i'm pointing at" ->
                    new Step("mine_iron", "pointed", 1);
            default -> counted(phrase);
        };
    }

    private static Step counted(String phrase) {
        for (var pattern : List.of(IRON, BRIDGE, LENGTH)) {
            var match = pattern.matcher(phrase);
            if (!match.matches()) continue;
            String number = match.group(1);
            int count = number.length() == 1 ? Integer.parseInt(number) : NUMBERS.indexOf(number) + 1;
            if (pattern == IRON) return new Step("mine_iron", "pointed", count);
            if (count <= 5) return new Step("bridge_preview", "pointed", count);
        }
        return null;
    }
}
