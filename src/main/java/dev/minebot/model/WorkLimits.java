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
            "^(?:块|塊|个|個|格|铁|鐵|矿|礦|米|[- ]?(?:blocks?|iron|ore|bridge)\\b|$|[,.!?，。！？、;；])");
    private static final Pattern UNRELATED = Pattern.compile(
            "钻石|鑽石|黄金|黃金|煤炭|\\b(?:diamonds?|gold|coal|copper|emeralds?|seconds?|minutes?|hours?|stacks?)\\b");
    // A noun containing "iron" or "bridge" is not an instruction. Bind the number to an
    // adjacent action, including a postposed verb in Chinese ("把那三块挖了").
    private static final Pattern AFTER_DIG = Pattern.compile(
            "(?:挖|挖取|挖出|採集?|采集?|開採|开采|\\b(?:mine|dig|dig out|excavate|extract)"
                    + "(?: (?:iron(?: ore)?|ore))?)(?: (?:only|just|up to|at most))?$");
    private static final Pattern BEFORE_DIG = Pattern.compile(
            "^(?:块|塊|个|個)(?:铁矿石?|鐵礦石?|铁|鐵)?(?:挖|採|采|開採|开采)");
    private static final Pattern FETCH = Pattern.compile(
            "\\b(?:bring|collect|gather|get|fetch)(?: me)?$");
    private static final Pattern ORE_OBJECT = Pattern.compile(
            "^(?:iron(?: ore)?(?: blocks?)?|ore(?: blocks?)?|blocks? of iron(?: ore)?)"
                    + "(?:$|[,.!?;]| (?:please|here|and|then|from|to)\\b)");
    private static final Pattern AFTER_BUILD = Pattern.compile(
            "(?:(?:搭|造|建|铺|鋪|搭建)(?:桥|橋)?|\\b(?:build|make|construct|place)"
                    + "(?: me)?(?: a| the)?(?: (?:cobblestone )?bridge)?|^(?:please )?bridge)$");
    private static final Pattern BEFORE_BUILD = Pattern.compile(
            "^(?:格|块|塊|米)(?:的)?(?:圆石|圓石)?直?[桥橋](?:搭|建|造|铺|鋪)");
    private static final Pattern SHORT_PREFIX = Pattern.compile(
            "(?:只|只要|要|就|改为|改成|最多|only|just|at most|make it)?");
    private static final Pattern SHORT_SUFFIX = Pattern.compile(
            "(?:块|塊|格|个|個|blocks?)?\\s*(?:就好|就行|吧|please)?[.!。！]?");

    private static String normalized(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replace('’', '\'').replace('−', '-').replaceAll("一(?:座|条|條|下|点|點|些|起|会儿|會兒)", "");
    }

    public static boolean negated(String text) { return NEGATIVE.matcher(normalized(text)).find(); }

    public static boolean mentionsWork(String text) {
        String body = normalized(text);
        return MINE.matcher(body).find() || BRIDGE.matcher(body).find();
    }

    /** Bind a bare answer only to the original skill. An installed task may narrow but never grow. */
    public WorkLimits clarified(String goal, String answer, boolean installed) {
        String body = normalized(answer);
        if (NEGATIVE.matcher(body).find() || negated(goal)) return NONE;
        var amount = QUANTITY.matcher(body);
        if (!amount.find()) return this;
        boolean mining = MINE.matcher(normalized(goal)).find();
        if (mining == BRIDGE.matcher(normalized(goal)).find()) return NONE;
        WorkLimits next;
        if (SHORT_PREFIX.matcher(body.substring(0, amount.start()).strip()).matches()
                && SHORT_SUFFIX.matcher(body.substring(amount.end()).strip()).matches()) {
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
            String token = match.group();
            int n = token.length() == 1 ? Character.digit(token.charAt(0), 10) : WORDS.indexOf(token);
            if (n < 0 && token.length() == 1) n = "零一二三四五六七八".indexOf(token);
            if (token.equals("两") || token.equals("兩")) n = 2;
            String before = body.substring(0, match.start()).stripTrailing();
            String after = body.substring(match.end()).stripLeading();
            boolean associated = mine
                    ? AFTER_DIG.matcher(before).find() || BEFORE_DIG.matcher(after).find()
                        || FETCH.matcher(before).find() && ORE_OBJECT.matcher(after).find()
                    : AFTER_BUILD.matcher(before).find() || BEFORE_BUILD.matcher(after).find();
            if (n < 1 || n > (bridge ? 5 : 8) || !UNIT.matcher(after).find() || !associated) return NONE;
            ceiling = n;
        }
        int bound = Math.max(1, ceiling);
        return new WorkLimits(mine ? bound : 0, bridge ? bound : 0, ceiling == 0);
    }
}
