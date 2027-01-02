package dev.minebot.task;

import dev.minebot.model.WorkLimits;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Local interruption policy. Only an entire stop utterance can bypass the model. */
enum TalkIntent {
    STOP, QUESTION, ORDER, WITHDRAW, UNCLEAR, CHAT;

    private static final String FOLLOW = "跟(?:着我|我|随我?|上来)?";
    private static final String MINE = "挖(?:掘)?(?:矿石?|铁(?:矿石?)?)?|采(?:集)?(?:矿石?|铁(?:矿石?)?)";
    private static final String BUILD = "搭(?:建)?桥|建桥|施工";
    private static final String ACTIVITY = "(?:" + FOLLOW + "|" + MINE + "|" + BUILD + "|工作|移动)";
    private static final Pattern STOP_ONLY = Pattern.compile(
            "(?:请|麻烦|先|马上|立刻|现在|给我|你)*+(?:不(?:用)?再?" + ACTIVITY + "了[吧啊]?"
            + "|(?:停|停下|停手|停工|停止|暂停|打住|别动|等一下|等等|等一等|原地待命"
            + "|停下来|停一停|(?:停|停止|暂停)一下|取消|(?:停止|暂停|取消)(?:任务|当前任务|" + ACTIVITY + ")"
            + "|(?:不要|别)(?:再)?(?:动|做|" + ACTIVITY + "))"
            + "(?:了|吧|啊)?)|(?:please )?(?:stop(?: now| following(?: me)?| mining| building| working)?"
            + "|pause|wait(?: here| a moment)?|hold on|cancel(?: the task)?|stay here)(?:,? please)?");
    private static final Pattern KEEP_GOING = Pattern.compile(
            "(?:(?:请|先)?(?:不要|别|不用)停(?:止|下|下来)?(?:[, ]*继续)?|继续|继续吧|"
            + "(?:please )?(?:don'?t stop|do not stop|keep going|continue))");
    private static final Map<String, Pattern> KEEP_ACTIVITY = Map.of(
            "follow", keepActivity(FOLLOW, "following(?: me)?"),
            "mine_iron", keepActivity(MINE, "mining(?: iron(?: ore)?)?"),
            "bridge", keepActivity(BUILD, "building(?: (?:a |the )?bridge)?|bridging"));

    private static Pattern keepActivity(String chinese, String english) {
        return Pattern.compile("(?:请|先)?(?:不要|别|不用)停(?:止|下来|下)?(?: *,? *继续)?(?:" + chinese + ")"
                + "|(?:please )?(?:don'?t|do not) stop (?:" + english + ")(?:,? please)?");
    }
    private static final Pattern REMEMBER = Pattern.compile(
            "(?iu)^(?:(?:请|請)?(?:帮我|幫我)?(?:记住|記住|记一下|記一下)[：:,， ]*+(.*)"
            + "|(?:please +)?remember\\b(?: +(?:that +)?(.*))?)");
    private static final Pattern INFORMATION = Pattern.compile(
            "^(?:如果|假如|假设|为什么|怎么回事|请问|请教|(?:(?:麻烦|请)你?)?告诉我|你在|你现在在|你刚才|刚才|代号|你好|谢谢|"
            + "(?:what|where|why|who|when|how|if|is|are|tell me|hello|thanks)\\b)"
            + "|会怎样|会怎么样|需要什么|在干什么|在做什么|进度如何|什么意思");
    // Completed work and location queries can omit punctuation. Bare 挖几块铁 is still an order.
    private static final Pattern WORK_QUESTION = Pattern.compile(
            "(?:(?:请|麻烦|帮我),? *)?(?:你?(?:现在)?(?:已经)?(?:(?:挖|采集?)(?:了|到了?|出了?)|还?剩下?|还?有)"
            + "(?:多少|几)[块个]?(?:铁(?:矿石?)?|矿石)?了?"
            + "|(?:附近的?|最近的)?(?:铁(?:矿石?)?|矿石|桥)在哪[里儿]?)呢?");
    private static final Pattern MOTION = Pattern.compile(
            "跟(?:随|着|我|上)|回来|返回|撤退|撤离|过来|带回来|交给|交付|送给|送过来|"
            + "\\b(?:follow|return|retreat|come (?:back|here|with)|walk with|deliver|hold|wait|bring|give)\\b");
    private static final Pattern CHANGE = Pattern.compile(
            "^(?:请|先|现在)?(?:改成|换成|改为|换为|改去|改派|转为|switch to |instead |change to )");
    private static final Pattern AMBIGUOUS = Pattern.compile(
            "^(?:换|改|再来|算了|那个|换一个|重来|switch\\b|change\\b|something else\\b|instead\\b)");

    /** Extract the original wording only for explicit, non-interrogative requests. */
    static String preference(String text) {
        String body = text.strip();
        var match = REMEMBER.matcher(body);
        if (body.endsWith("?") || body.endsWith("？") || !match.matches()) return "";
        String note = match.group(1) != null ? match.group(1) : match.group(2);
        return note == null ? "" : note.strip();
    }

    static TalkIntent classify(String text) {
        String body = normalize(text);
        if (STOP_ONLY.matcher(body).matches()) return STOP;
        // Advice may itself contain an order, a quantity, or a cancellation.
        if (REMEMBER.matcher(body).lookingAt() || REMEMBER.matcher(text.strip()).lookingAt()) return QUESTION;
        // A confirmation question such as 不挖了？ must not withdraw an existing task.
        String question = body.endsWith("?") ? body.replaceFirst("\\?+$", "").stripTrailing() : body;
        // Quoting or questioning a continuation never releases a held order.
        if (keepsGoing(question.replaceAll("^[“‘\"']|[”’\"']$", "").strip()) || INFORMATION.matcher(body).find()
                || WORK_QUESTION.matcher(question).matches() || question.endsWith("吗") || question.endsWith("么")
                || body.endsWith("?") && STOP_ONLY.matcher(question).matches()) return QUESTION;
        if (WorkLimits.negated(text)) return WITHDRAW;
        if (MOTION.matcher(body).find() || WorkLimits.mentionsWork(body)) {
            if (body.endsWith("?") && !body.matches("(?:(?:can|could|would) you |请|麻烦|帮我).*")
                    && !body.matches("(?:mine|dig|build|bridge)\\b.*[.!。].+")) return QUESTION;
            return ORDER;
        }
        if (AMBIGUOUS.matcher(body).find()) return UNCLEAR;
        return body.endsWith("?") ? QUESTION : CHAT;
    }

    static boolean keepsGoing(String text) {
        String body = normalize(text);
        return KEEP_GOING.matcher(body).matches()
                || KEEP_ACTIVITY.values().stream().anyMatch(pattern -> pattern.matcher(body).matches());
    }

    static boolean continuesAction(String text, String action) {
        String body = normalize(text);
        var specific = KEEP_ACTIVITY.get(action);
        return KEEP_GOING.matcher(body).matches() || specific != null && specific.matcher(body).matches();
    }

    static boolean replacesQuestion(String text) {
        String body = normalize(text);
        return CHANGE.matcher(body).find() || body.matches(
                "(?:请|现在|一起|先|帮我)*+(?:跟(?:随|着|我|上)|回来|返回|撤退|撤离|过来).*"
                + "|(?:please )?(?:follow|return|retreat|come back|walk with)\\b.*");
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT)
                .replace('’', '\'').replaceAll("\\s+", " ").replaceFirst("[.!。]+$", "").strip()
                .replaceAll("(?<=\\p{IsHan}) (?=\\p{IsHan})", "");
    }
}
