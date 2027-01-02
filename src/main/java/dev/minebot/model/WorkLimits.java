package dev.minebot.model;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** A ceiling, never an instruction to act. Ambiguous amounts require a new clarification. */
public record WorkLimits(int iron, int bridge, boolean defaulted) {
    public static final WorkLimits NONE = new WorkLimits(0, 0, false);
    private static final List<String> WORDS = List.of("zero", "one", "two", "three", "four", "five",
            "six", "seven", "eight");
    private static final Pattern MINE = Pattern.compile(
            "挖|採礦|采矿|开采|開採|铁|鐵|矿石|礦石|\\b(?:mine|mining|dig|excavate|extract|iron|ore|vein)\\b");
    private static final Pattern BRIDGE = Pattern.compile("桥|橋|\\b(?:bridge|bridging)\\b");
    private static final Pattern NEGATIVE = Pattern.compile(
            "别|別|不要|不想|不能|禁止|不要再|停下|取消|不许|不准|不用|无需|不必|停止|莫挖|不挖|不采|不搭"
            + "|\\b(?:no|not|never|stop|cancel|avoid|without|don'?t|can'?t|shouldn'?t|wouldn'?t)\\b");
    private static final Pattern QUANTITY = Pattern.compile(
            "[0-9]+|[零〇一二两兩三四五六七八九十百千万億亿]+|(?<![a-z])(?:zero|one|two|three|four|five|six|seven|"
            + "eight|nine|ten|eleven|twelve|dozen|[a-z]+teen|twenty|thirty|forty|fifty|sixty|seventy|eighty|"
            + "ninety|hundred|thousand|million|half|double|twice)(?![a-z])");
    private static final Pattern UNIT = Pattern.compile(
            "^(?:块|塊|个|個|格|铁|鐵|矿|礦|米|[- ]?(?:blocks?|iron|ore|bridge)\\b|and\\b|$|[,.!?，。！？、;；])");
    private static final Pattern UNRELATED = Pattern.compile(
            "钻石|鑽石|黄金|黃金|煤炭|\\b(?:diamonds?|gold|coal|copper|emeralds?|seconds?|minutes?|hours?|stacks?)\\b");
    // Match the complete command prefix within the clause containing the amount. Just
    // matching the closest verb would let a statement like "I mine eight ..." set a cap.
    private static final Pattern CLAUSE = Pattern.compile("[,.!?;:。、]");
    private static final String REQUEST = "(?:(?:then|please|can you|could you|would you|just|only) +)*+";
    private static final String REQUEST_ZH =
            "(?:请|請|麻烦|麻煩|帮我|幫我|帮忙|幫忙|给我|給我|在这[儿里]?|在這[兒裡]?|这里|這裡|能不能|能|可以|先|再|只|最多)*+";
    private static final Pattern BEFORE_AMOUNT = Pattern.compile(REQUEST_ZH + "(?:把|将|將)?[那这這]?");
    private static final Pattern AFTER_DIG = Pattern.compile(
            REQUEST_ZH + "(?:挖|挖取|挖出|採集?|采集?|開採|开采)(?:那|这|這|最多)?"
                    + "|" + REQUEST + "(?:mine|dig|dig out|excavate|extract)"
                    + "(?: (?:iron(?: ore)?|ore))?(?: (?:only|just|up to|at most))?");
    private static final Pattern BEFORE_DIG = Pattern.compile(
            "^(?:块|塊|个|個)(?:铁矿石?|鐵礦石?|铁|鐵)?(?:挖|採|采|開採|开采)");
    // A fetch request can imply mining only when it is the entire ore request.
    private static final Pattern FETCH = Pattern.compile(REQUEST + "(?:bring|collect|gather|fetch)(?: me)?");
    private static final Pattern ORE_OBJECT = Pattern.compile(
            "(?:iron(?: ore)?(?: blocks?)?|ore(?: blocks?)?|blocks? of iron(?: ore)?)"
                    + "(?: (?:please|here))?[.!?]?");
    private static final Pattern AFTER_BUILD = Pattern.compile(
            REQUEST_ZH + "(?:搭|造|建|铺|鋪|搭建)(?:桥|橋)?|" + REQUEST
                    + "(?:bridge|(?:build|make|construct|place)(?: me)?(?: a| the)?(?: (?:cobblestone )?bridge)?)");
    private static final Pattern BEFORE_BUILD = Pattern.compile(
            "^(?:格|块|塊|米)(?:的)?(?:圆石|圓石)?直?[桥橋](?:搭|建|造|铺|鋪)");
    private static final Pattern SHORT_PREFIX = Pattern.compile(
            "(?:只|只要|要|就|改为|改成|最多|only|just|at most|make it)?");
    private static final Pattern SHORT_SUFFIX = Pattern.compile(
            "(?:块|塊|格|个|個|blocks?)?\\s*(?:就好|就行|吧|please)?[.!。！]?");
    private static final Pattern TOTAL = Pattern.compile(
            "(?:(?:总共|總共|一共) *([1-8一二两兩三四五六七八]) *[块塊格] *就[够夠]了"
                    + "|([1-8]|one|two|three|four|five|six|seven|eight) +blocks? +total)[.!。]?");

    private static String normalized(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replace('’', '\'').replace('−', '-').replaceAll("一(?:座|条|條|下|点|點|些|起|会儿|會兒)", "");
    }

    public static boolean negated(String text) { return NEGATIVE.matcher(normalized(text)).find(); }

    public static boolean mentionsWork(String text) {
        String body = normalized(text);
        return MINE.matcher(body).find() || BRIDGE.matcher(body).find();
    }

    private static String totalAmount(String text) {
        var total = TOTAL.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT));
        if (!total.matches()) return null;
        return total.group(1) == null ? total.group(2) : total.group(1);
    }

    /** Outside a question only an explicit, smaller total can amend an installed work order. */
    public boolean lowersTotal(String text) {
        var amount = totalAmount(text);
        if (amount == null || iron > 0 && text.contains("格")) return false;
        int count = quantity(amount);
        return count > 0 && count < iron + bridge;
    }

    /** A bare amount like 改成两块 narrows the existing order without sampling another target. */
    public static boolean quantityAnswer(String text) {
        if (totalAmount(text) != null) return true;
        String body = normalized(text);
        var amount = QUANTITY.matcher(body);
        return amount.find() && SHORT_PREFIX.matcher(body.substring(0, amount.start()).strip()).matches()
                && SHORT_SUFFIX.matcher(body.substring(amount.end()).strip()).matches();
    }

    public static boolean changesSkill(String goal, String answer) {
        String before = normalized(goal), after = normalized(answer);
        return MINE.matcher(after).find() && !MINE.matcher(before).find()
                || BRIDGE.matcher(after).find() && !BRIDGE.matcher(before).find();
    }

    /** Bind a bare answer only to the original skill. An installed task may narrow but never grow. */
    public WorkLimits clarified(String goal, String answer, boolean installed) {
        String total = totalAmount(answer);
        String body = total == null ? normalized(answer) : total;
        if (NEGATIVE.matcher(body).find() || negated(goal)) return NONE;
        var amount = QUANTITY.matcher(body);
        if (!amount.find()) return this;
        boolean mining = MINE.matcher(normalized(goal)).find();
        if (mining == BRIDGE.matcher(normalized(goal)).find()
                || total != null && mining && answer.contains("格")) return NONE;
        WorkLimits next;
        if (total != null || quantityAnswer(answer)) {
            next = parse((mining ? "mine " : "bridge ") + amount.group());
        } else next = parse(answer);
        int count = mining ? next.iron : next.bridge;
        // The latest answer may be invalid (zero), but it can never erase an explicit original cap.
        var original = parse(goal);
        if (!original.defaulted && original.iron + original.bridge > 0)
            count = Math.min(count, original.iron + original.bridge);
        if (installed || !defaulted && iron + bridge > 0) count = Math.min(count, iron + bridge);
        return new WorkLimits(mining ? count : 0, mining ? 0 : count, false);
    }

    private static int quantity(String token) {
        if (token.length() != 1) return WORDS.indexOf(token);
        if (token.equals("两") || token.equals("兩")) return 2;
        int n = Character.digit(token.charAt(0), 10);
        return n < 0 ? "零一二三四五六七八".indexOf(token) : n;
    }

    public static WorkLimits parse(String text) {
        String body = normalized(text);
        boolean mine = MINE.matcher(body).find();
        boolean bridge = BRIDGE.matcher(body).find();
        if (mine == bridge || NEGATIVE.matcher(body).find() || UNRELATED.matcher(body).find()) return NONE;
        var match = QUANTITY.matcher(body);
        int ceiling = 0;
        while (match.find()) {
            if (ceiling != 0 || match.start() > 0 && "-+./".indexOf(body.charAt(match.start() - 1)) >= 0)
                return NONE;
            int n = quantity(match.group());
            String prefix = body.substring(0, match.start()).strip();
            var delimiters = CLAUSE.matcher(prefix);
            int start = 0;
            while (delimiters.find()) start = delimiters.end();
            String before = prefix.substring(start).stripLeading();
            String after = body.substring(match.end()).stripLeading();
            boolean associated = mine
                    ? AFTER_DIG.matcher(before).matches()
                        || FETCH.matcher(prefix).matches() && ORE_OBJECT.matcher(after).matches()
                    : AFTER_BUILD.matcher(before).matches();
            if (!associated && BEFORE_AMOUNT.matcher(before).matches())
                associated = (mine ? BEFORE_DIG : BEFORE_BUILD).matcher(after).find();
            if (n < 1 || n > (bridge ? 5 : 8) || !UNIT.matcher(after).find() || !associated) return NONE;
            ceiling = n;
        }
        int bound = Math.max(1, ceiling);
        return new WorkLimits(mine ? bound : 0, bridge ? bound : 0, ceiling == 0);
    }
}
