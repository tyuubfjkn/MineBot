package dev.minebot.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import java.util.List;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.ScoreHolderArgument;

/** Each public form drives both the serialized command tree and the in-game reference. */
record CommandCatalog(String syntax, String description) {
    static final List<CommandCatalog> FORMS = List.of(
            form("stop all", "急停自己的全部伙伴，取消排队召唤，无需模型。"),
            form("help [group]", "查看所有用法，或只查一个分组。"),
            form("talk <target> <message>", "对在线伙伴说“停”无需模型。聊天、委托任务需要模型使用权，请求可能计费。"),
            form("context status <target>", "查看在线伙伴或指定团队的上下文上限和估算用量，无需调用模型。"),
            form("context show <target>", "私下查看该会话的脱敏摘要。个人和团队会话各自独立。"),
            form("context compact <target>", "在本地将较早的对话整理成摘要。"),
            form("context clear <target>", "清空该会话的上下文，丢弃尚未返回的回复。"),
            form("context limit <target> <8192..65536>", "设置该会话的上下文上限，默认 65536 个 token。"),
            form("context transfer <target>", "切换模型接口后，申请将上一接口的摘要转交给当前接口。"),
            form("context confirm <target>", "在 30 秒内确认转交摘要。须指定申请时的同一组伙伴。"),
            form("command stop <target>", "停止自己的伙伴并废弃旧计划，也可取消召唤。"),
            form("command wait <target>", "中止动作，让在线伙伴原地待命。"),
            form("command follow <target>", "持续跟随。仅主人处于生存模式时可用。"),
            form("command return <target>", "返回主人附近，到达后待命。"),
            form("command retreat <target>", "停止当前工作并撤离。"),
            form("command mine <target> iron <1..8>", "采集对准的铁矿。须获施工授权，多位伙伴共享数量上限。"),
            form("command deliver <target>", "交付本次已捡到且尚未交付的矿物。"),
            form("command bridge <target> <1..5>", "预览圆石直桥。须获施工授权，多位伙伴中仅首位施工。"),
            form("command confirm <name>", "在 30 秒内确认该伙伴的一次手动搭桥预览。"),
            form("command resume <name>", "补给后复核停滞任务，AI 可能计费。已急停的任务不能恢复。"),
            form("bot create <name>", "占用一个名额并排队上线。需要登记权限和空余名额。"),
            form("bot join <target>", "召回已登记的伙伴。单机空名单可首次登记 MineBot。"),
            form("bot leave <target>", "停工、保存并下线，保留登记与背包。"),
            form("bot status [target]", "查看自己的伙伴，含离线或冻结的伙伴。省略目标时也显示名额。"),
            form("bot status all <1..32>", "按页查看，每页 8 位，不能超过实际页数。"),
            form("bot rename <name> <newName>", "修改显示名，之后用新名字下令。"),
            form("bot resetname <name>", "恢复初始名字。"),
            form("bot skin list", "有登记权限或已有伙伴时可列出可选皮肤。"),
            form("bot skin status <name>", "查看皮肤选择及验证状态。"),
            form("bot skin set <name> <skin>", "选择目录中的皮肤，下次上线生效。"),
            form("bot skin reset <name>", "恢复默认皮肤，下次上线生效。"),
            form("config model setup", "仅单机原房主可打开设置。同地址可只改模型名，勿在聊天中输入密钥。"),
            form("config model status", "查看模型状态、用量和间隔，不发起请求。多人服需查看权限。"),
            form("config model test", "仅单机原房主可发送一次最小连接测试，可能计费。"),
            form("config model interval <5..60>", "仅单机原房主可设置活动任务摘要间隔（秒）。重要事件可提前请求。"),
            form("config model limit <1..1000>", "仅单机原房主可设置本次世界会话的模型请求上限，保留已用量。"),
            form("config model off", "仅单机原房主可停用模型，取消 AI 任务并清除会话凭据。"),
            form("config work preview", "仅单机原房主可预览施工范围，不会开工。"),
            form("config work confirm", "仅单机原房主可确认区域授权，有效 10 分钟。手动搭桥仍须单独确认。"),
            form("config work status", "查看本机施工区或多人服当前位置的施工权限。"),
            form("config work off", "仅单机原房主可撤销施工授权并中止相关工作。"),
            form("admin limit [player|UUID]", "仅名额管理员可查本人或指定玩家的登记上限。控制台须指定玩家。"),
            form("admin limit <player|UUID> <0..255>", "仅名额管理员可改登记上限。离线也占名额，超额按登记顺序冻结，0 停用全部。"),
            form("admin limit <player|UUID> reset", "仅名额管理员可恢复默认上限 1，解冻后须手动召回。"));

    private static CommandCatalog form(String syntax, String description) {
        return new CommandCatalog(syntax, description);
    }

    String operation() {
        String[] tokens = syntax.split(" ", 3);
        return Order.CHILDREN.containsKey(tokens[0]) ? tokens[1] : tokens[0];
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var root = LiteralArgumentBuilder.<CommandSourceStack>literal("minebot").executes(MineBotCommand::command);
        for (var form : FORMS) {
            String[] tokens = form.syntax.split(" ");
            root.then(form.branch(tokens, 0));
            if (Order.CHILDREN.containsKey(tokens[0])) root.then(form.branch(tokens, 1));
        }
        dispatcher.register(root);
    }

    private ArgumentBuilder<CommandSourceStack, ?> branch(String[] tokens, int index) {
        String token = tokens[index];
        ArgumentBuilder<CommandSourceStack, ?> node;
        if (token.startsWith("<") || token.startsWith("[")) {
            String key = token.substring(1, token.length() - 1);
            if (key.contains("..")) {
                String[] bounds = key.split("\\.\\.");
                node = RequiredArgumentBuilder.<CommandSourceStack, Integer>argument("count",
                        CommandArguments.number(Integer.parseInt(bounds[0]), Integer.parseInt(bounds[1])));
            } else if (key.equals("message")) {
                node = RequiredArgumentBuilder.<CommandSourceStack, String>argument(key, CommandArguments.tail());
            } else {
                // Vanilla's space-delimited token supports commas, Unicode and punctuation. Never resolve
                // a score holder or selector. Order.parse and the owner's registry validate the raw names.
                node = RequiredArgumentBuilder.<CommandSourceStack, ScoreHolderArgument.Result>argument(key,
                        ScoreHolderArgument.scoreHolder()).suggests(CommandArguments.suggestions());
            }
        } else {
            node = LiteralArgumentBuilder.literal(token);
        }
        node.executes(MineBotCommand::command); // Incomplete forms get a private syntax hint from Order.parse.
        if (index + 1 < tokens.length) {
            if (tokens[index + 1].equals("[group]")) {
                for (String topic : Order.GROUPS)
                    node.then(LiteralArgumentBuilder.<CommandSourceStack>literal(topic).executes(MineBotCommand::command));
                for (String topic : Order.OPERATIONS)
                    node.then(LiteralArgumentBuilder.<CommandSourceStack>literal(topic).executes(MineBotCommand::command));
            } else node.then(branch(tokens, index + 1));
        }
        return node;
    }
}
