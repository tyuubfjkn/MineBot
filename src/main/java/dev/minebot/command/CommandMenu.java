package dev.minebot.command;

import dev.minebot.bot.BotId;
import dev.minebot.bot.BotRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;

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
                // The original host can discover setup through talk while the local model is off.
                case "talk" -> active && (local || model.use());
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
        return Order.CHILDREN.getOrDefault(group, List.of()).stream().filter(operations::contains).toList();
    }

    String help(String topic) {
        if (topic.isEmpty()) {
            String example = operations.contains("join") && local && !hasUsableCompanions
                    ? "/minebot bot join MineBot" : "/minebot bot status";
            return "Use /minebot help <group> · " + String.join(", ", groups()) + "\nTry " + example;
        }
        if (operations.contains(topic)) return usage(topic);
        var children = children(topic);
        if (children.isEmpty()) throw new IllegalArgumentException(Order.help(""));
        return children.stream().map(this::usage).collect(Collectors.joining("\n"));
    }

    String syntaxError(String op) {
        return operations.contains(op) ? usage(op) : Order.help("");
    }

    // Successful actions can change their own visibility, e.g. the last free slot has just been taken.
    String usage(String op) {
        if (!local && (op.equals("model") || op.equals("work"))) return "Use /minebot config " + op + " status";
        if (op.equals("skin") && !hasUsableCompanions) return "Use /minebot bot skin list";
        if (op.equals("join") && local && !hasUsableCompanions) return "Use /minebot bot join MineBot";
        return Order.help(op);
    }
}
