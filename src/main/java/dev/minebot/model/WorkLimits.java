package dev.minebot.model;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** A ceiling, never an instruction to act. Ambiguous amounts require a new clarification. */
public record WorkLimits(int iron, int bridge, boolean defaulted) {
    private static final WorkLimits NONE = new WorkLimits(0, 0, false);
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

    public static WorkLimits parse(String text) {
        String body = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replace('’', '\'').replace('−', '-').replaceAll("一(?:座|条|條|下|点|點|些|起|会儿|會兒)", "");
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
            if (n < 1 || n > (bridge ? 5 : 8) || !UNIT.matcher(body.substring(match.end()).stripLeading()).find())
                return NONE;
            ceiling = n;
        }
        int bound = Math.max(1, ceiling);
        return new WorkLimits(mine ? bound : 0, bridge ? bound : 0, ceiling == 0);
    }
}
