package dev.minebot.command;

import dev.minebot.bot.BotId;
import dev.minebot.bot.BotRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

/** A fresh view for help and completion. Execution always checks the live session again. */
record CommandMenu(List<String> operations, boolean local, boolean hasUsableCompanions) {
    record ModelAccess(boolean viewStatus, boolean use) {}

    static CommandMenu forPlayer(BotRegistry registry, UUID owner, boolean local, boolean admin, boolean pending,
                                 ModelAccess model, Predicate<BotId> online, Predicate<BotId> sameDimension) {
        var roster = registry == null ? List.<BotId>of() : registry.roster(owner);
        boolean creator = registry == null ? local : registry.canCreate(owner);
        boolean create = creator && !pending && (registry == null || roster.size() < registry.limit(owner));
        boolean usable = false, active = false, nearby = false;
        for (var id : roster) {
            if (registry.frozen(owner, id)) continue;
            usable = true;
            if (online.test(id)) {
                active = true;
                if (sameDimension.test(id)) {
                    nearby = true;
                    break;
                }
            }
        }
        var result = new ArrayList<String>();
        for (String op : Order.OPERATIONS) {
            boolean visible = switch (op) {
                case "help", "status" -> true;
                case "limit" -> admin;
                case "create" -> create;
                case "join" -> usable || local && roster.isEmpty() && create;
                case "rename", "resetname" -> usable;
                case "skin" -> creator || !roster.isEmpty();
                case "stop", "leave" -> pending || !roster.isEmpty();
                case "model" -> local || model.viewStatus();
                // A local stop and context controls need no provider or budget.
                case "talk", "context" -> active;
                case "work" -> local || !roster.isEmpty();
                case "wait" -> active;
                default -> nearby;
            };
            if (visible) result.add(op);
        }
        return new CommandMenu(List.copyOf(result), local, usable);
    }

    List<String> groups() {
        return Order.GROUPS.stream().filter(group -> operations.contains(group) || !children(group).isEmpty()).toList();
    }

    List<String> children(String group) {
        if (group.equals("context")) return operations.contains(group) ? Order.CONTEXT : List.of();
        return Order.CHILDREN.getOrDefault(group, List.of()).stream().filter(operations::contains).toList();
    }

    String help(String topic) {
        var lines = new ArrayList<String>();
        for (var form : CommandCatalog.FORMS) {
            var op = form.operation();
            if (!topic.isEmpty() && !form.syntax().startsWith(topic + " ") && !op.equals(topic)) continue;
            String unavailable = operations.contains(op) ? "" : "（当前不可用）";
            lines.add("/minebot " + form.syntax() + " · " + form.description() + unavailable);
            if (form.syntax().equals("stop all")) {
                lines.add("分组 · " + String.join("、", Order.GROUPS));
                lines.add("target 可填名字、英文逗号分隔的名单或 all。name 只填一位。方括号表示可省略。");
                lines.add("只能指挥自己的伙伴。行动通常要求伙伴在线、未冻结且同维度。");
            }
        }
        if (local && !hasUsableCompanions && operations.contains("join")
                && (topic.isEmpty() || topic.equals("bot") || topic.equals("join")))
            lines.add("首次召回示例 · /minebot bot join MineBot");
        if (lines.isEmpty()) throw new IllegalArgumentException(Order.help(""));
        return String.join("\n", lines);
    }

    String syntaxError(String op) {
        return Order.help(op);
    }

    String usage(String op) {
        return Order.help(op);
    }
}
