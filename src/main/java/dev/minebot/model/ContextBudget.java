package dev.minebot.model;

import com.google.gson.JsonPrimitive;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Local estimates only. Providers do not share a tokenizer or a standard window discovery API. */
public final class ContextBudget {
    private static final int FRAMING = 32;
    private static final Pattern WINDOW = Pattern.compile("(?i)(?:^|[-_:/]|(?<!\\d)\\.)(?:ctx|context)?([1-9]\\d?)k$");

    private ContextBudget() {}

    static int declared(String model) {
        var suffix = WINDOW.matcher(model);
        return suffix.find() ? Math.min(65536, Integer.parseInt(suffix.group(1)) * 1024) : 65536;
    }

    /**
     * Approximate one token per three ASCII letters in a word (including a common leading space),
     * per two digits, or per punctuation/other ASCII character. Allow two per Han character and
     * one per UTF-8 byte elsewhere. Measure the text seen by the model, including inner JSON escapes.
     */
    public static int estimate(String text) {
        long cost = 0;
        for (int i = 0; i < text.length();) {
            int ch = text.codePointAt(i);
            i += Character.charCount(ch);
            if (letter(ch)) {
                int start = i - 1;
                while (i < text.length() && letter(text.charAt(i))) i++;
                cost += (i - start + 2L) / 3;
            } else if (ch >= '0' && ch <= '9') {
                int start = i - 1;
                while (i < text.length() && text.charAt(i) >= '0' && text.charAt(i) <= '9') i++;
                cost += (i - start + 1L) / 2;
            } else if (ch == ' ' && i < text.length() && letter(text.charAt(i))) {
                // The following word accounts for this space.
            } else if (ch < 128) cost++;
            else if (ch < 2048 || Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN) cost += 2;
            else cost += Character.charCount(ch) == 1 ? 3 : 4;
        }
        return (int) Math.min(cost, Integer.MAX_VALUE);
    }

    private static boolean letter(int ch) {
        return ch >= 'A' && ch <= 'Z' || ch >= 'a' && ch <= 'z';
    }

    /** Worker only. Never elide instructions, corrections, progress or actors to make room. */
    static String fit(String system, WorldSummary summary, int window, int output) {
        // At 64K the soft shares are 2K instructions, 4K world, 8K task, 8K notes and 38K history.
        // Only output (at least 4K proportionally) and framing are reserved. Unused shares flow back.
        long input = window - Math.max(output, (window + 15L) / 16) - FRAMING - estimate(system);
        if (input < 0) throw new ModelClient.Failure(ModelClient.Kind.CAPACITY);
        var turns = summary.history();
        var notes = summary.notes();
        String mandatory = summary.json(turns.size(), notes.size());
        long room = input - estimate(mandatory);
        if (room < 0) throw new ModelClient.Failure(ModelClient.Kind.CAPACITY);
        if (turns.isEmpty() && notes.isEmpty()) return mandatory;

        // Keep the latest whole exchange when it fits, then protect a soft share for compact notes.
        var history = new Suffix<>(turns, "history", t -> t.json().toString());
        var memory = new Suffix<>(notes, "notes", n -> new JsonPrimitive(n).toString());
        history.take(room);
        memory.fill(Math.min(window / 8, room - history.used));
        history.fill(room - memory.used);
        memory.fill(room - history.used);
        String packed = summary.json(history.first, memory.first);
        if (estimate(packed) > input) throw new ModelClient.Failure(ModelClient.Kind.CAPACITY);
        return packed;
    }

    /** Separators are punctuation, so array entries can be measured independently in linear time. */
    private static final class Suffix<T> {
        final List<T> entries;
        final Function<T, String> json;
        final int overhead;
        int first, used;

        Suffix(List<T> entries, String key, Function<T, String> json) {
            this.entries = entries;
            this.json = json;
            overhead = estimate(",\"" + key + "\":[]");
            first = entries.size();
        }

        boolean take(long limit) {
            if (first == 0) return false;
            long next = (long) used + (used == 0 ? overhead : 1) + estimate(json.apply(entries.get(first - 1)));
            if (next > limit) return false;
            first--;
            used = (int) next;
            return true;
        }

        void fill(long limit) {
            while (take(limit)) { /* whole entries only */ }
        }
    }
}
