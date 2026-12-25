package dev.minebot.command;

/** The complete text following /ai. Only the outer ASCII braces delimit the message. */
public record Envelope(String selector, String message) {
    static final String USAGE = "Use /ai BotName {message}.";

    public static Envelope parse(String tail) {
        if (tail == null || tail.codePoints().anyMatch(c -> Character.isISOControl(c)
                || Character.getType(c) == Character.SURROGATE)) throw invalid();
        int separator = tail.indexOf(' ');
        if (separator < 1) throw invalid();
        String selector = tail.substring(0, separator);
        String body = tail.substring(separator + 1).strip();
        if (body.length() < 3 || body.charAt(0) != '{' || body.charAt(body.length() - 1) != '}')
            throw invalid();
        String message = body.substring(1, body.length() - 1).strip();
        if (message.isEmpty() || message.indexOf('{') >= 0 || message.indexOf('}') >= 0
                || selector.indexOf('{') >= 0 || selector.indexOf('}') >= 0) throw invalid();
        return new Envelope(selector, message);
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException(USAGE); }
}
