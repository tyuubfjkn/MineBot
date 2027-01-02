package dev.minebot.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import dev.minebot.bot.BotId;
import dev.minebot.bot.BotRegistry;
import dev.minebot.bot.SessionManager;
import dev.minebot.display.StatusText;
import dev.minebot.skill.Deliver;
import dev.minebot.skin.SkinService;
import dev.minebot.survival.Needs;
import dev.minebot.survival.Vitals;
import dev.minebot.task.SupplyPause;
import dev.minebot.task.Step;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;

/** One-release compatibility entry. Fixed actions share the new command's authorization and execution. */
public final class AiCommand {
    enum SessionAction { JOIN, LEAVE, STATUS, STOP, WAIT, RESUME, FOLLOW, RETURN, RETREAT }

    private AiCommand() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal("ai")
                .executes(ctx -> MineBotCommand.command(ctx, true))
                .then(RequiredArgumentBuilder.<CommandSourceStack, String>argument("tail", CommandArguments.tail())
                        .executes(ctx -> MineBotCommand.command(ctx, true))));
    }

    public static int dispatch(ServerPlayer source, String tail) {
        return MineBotCommand.dispatch(source, "ai", tail);
    }

    static String fixed(SessionManager manager, UUID owner, Order order, List<BotId> ids, Consumer<String> errors) {
        if (ids.size() > 1 && !order.all() &&
                List.of("deliver", "follow", "return", "retreat").contains(order.operation()))
            return manager.runner().issueTogether(owner, ids, order.operation());
        return apply(manager.registry(), owner, order, ids,
                (id, action) -> session(manager, owner, id, action),
                (targets, step) -> {
                    if (targets.size() > 1) return manager.runner().mineTogether(owner, targets, step.count());
                    var id = targets.getFirst();
                    return step.action().equals("confirm") ? manager.runner().confirm(owner, id)
                            : manager.runner().issue(owner, id, step);
                }, (id, words) -> skin(manager.skins(), id, words, errors), errors);
    }

    /** In-process emergency stop uses the same authorization, per-body errors and delivery receipts. */
    public static String stop(SessionManager manager, UUID owner, List<BotId> targets) {
        return each(manager.registry(), owner, targets, id -> " is " + session(manager, owner, id, SessionAction.STOP));
    }

    static String session(SessionManager manager, UUID owner, BotId id, SessionAction action) {
        switch (action) {
            case JOIN -> manager.queueJoin(owner, id);
            case LEAVE -> {
                manager.leave(owner, id);
                return "leaving (leave requested)";
            }
            case STOP, WAIT -> {
                var slot = manager.task(id).orElse(null);
                int tossed = slot != null && !slot.plan().isEmpty() && slot.plan().getFirst().action().equals("deliver")
                        ? slot.outcome().completed() : 0;
                if (action == SessionAction.STOP) manager.stop(owner, id);
                else manager.waitHere(owner, id);
                if (tossed > 0) return slot.status() + ". Tossed " + Deliver.quantity(tossed) + ".";
            }
            case FOLLOW, RETURN, RETREAT -> manager.runner().issue(owner, id,
                    new Step(action.name().toLowerCase(Locale.ROOT), "owner", 0));
            case RESUME, STATUS -> {
                if (action == SessionAction.RESUME) {
                    var preview = manager.resume(owner, id);
                    if (preview != null) return preview.contains("/minebot command confirm ")
                            ? "awaiting confirmation. " + preview : preview;
                }
                String model = action == SessionAction.STATUS
                        ? manager.model().status(owner).map(text -> " · Model · " + text).orElse("") : "";
                var blocked = manager.inactiveReason(owner, id);
                if (blocked.isPresent()) return blocked.get();
                var bot = manager.body(id).orElse(null);
                if (bot != null) {
                    var slot = manager.task(id).orElse(null);
                    if (slot == null) return "unavailable" + model;
                    var vitals = Vitals.read(bot);
                    var gaps = Needs.observe(bot, vitals, slot.pause().map(SupplyPause::gaps).orElse(Map.of()));
                    return "online · " + StatusText.details(slot, vitals, manager.guard().alert(id).name())
                            + " · " + bot.level().dimension().identifier()
                            + manager.agents().status(id) + manager.requests().status(slot)
                            + (gaps.isEmpty() ? "" : " · " + Needs.describe(gaps))
                            + " · " + Vitals.equipment(bot) + model;
                }
                var state = manager.state(id);
                return (state == SessionManager.State.ONLINE ? "unavailable" : state.name().toLowerCase(Locale.ROOT))
                        + model;
            }
        }
        var state = manager.state(id);
        if (state == SessionManager.State.ONLINE)
            return manager.task(id).map(slot -> "online and " + slot.status()).orElse("unavailable");
        return state.name().toLowerCase(Locale.ROOT);
    }

    private static final String SAVE_FAILED =
            "Companion profile could not be saved. Profiles are disabled. Contact the server owner.";

    static void respond(Function<Consumer<String>, String> command, Consumer<String> send, Consumer<String> notifyCaller) {
        // A completed write may invoke its observer inline, even before the command returns.
        var sent = new CompletableFuture<Void>();
        String result = command.apply(message -> sent.thenRun(() -> notifyCaller.accept(message)));
        send.accept(result);
        sent.complete(null);
    }

    static void reportFailure(CompletionStage<Void> write, Consumer<String> privateFailure) {
        write.whenComplete((ignored, error) -> {
            if (error != null) privateFailure.accept(SAVE_FAILED);
        });
    }

    static String reportRename(CompletionStage<Void> write, String name, Consumer<String> feedback) {
        write.whenComplete((ignored, error) -> {
            if (error != null) feedback.accept(SAVE_FAILED);
            else feedback.accept(name == null ? "Companion name reset." : "Companion name set to " + name + ".");
        });
        return "Saving profile.";
    }

    static String skin(SkinService skins, BotId id, String[] words, Consumer<String> privateFailure) {
        return switch (words[1]) {
            case "list" -> {
                var names = skins.list();
                yield names.isEmpty() ? "No custom skins configured." : "Available skins · " + String.join(", ", names);
            }
            case "set" -> {
                skins.select(id, words[2], () -> privateFailure.accept(SAVE_FAILED));
                yield "Checking skin for next join. Use /minebot bot skin status <name> for the result.";
            }
            case "reset" -> {
                reportFailure(skins.resetAsync(id), privateFailure);
                yield "Saving default skin for next join. Use /minebot bot skin status <name> for the result.";
            }
            default -> skins.status(id);
        };
    }

    static String apply(BotRegistry registry, UUID owner, Order order, List<BotId> targets,
                        BiFunction<BotId, SessionAction, String> session, BiFunction<List<BotId>, Step, String> skill,
                        BiFunction<BotId, String[], String> skin, Consumer<String> privateFailure) {
        BotId id = targets.getFirst();
        String verb = order.operation();
        return switch (verb) {
            case "skin" -> {
                String[] args = order.value().isEmpty() ? new String[]{"skin", order.setting()}
                        : new String[]{"skin", order.setting(), order.value()};
                yield registry.displayName(owner, id) + " · " + skin.apply(id, args);
            }
            case "join", "leave", "status", "stop", "wait", "resume", "follow", "return", "retreat" -> {
                var action = SessionAction.valueOf(verb.toUpperCase(Locale.ROOT));
                yield each(registry, owner, targets, bot -> {
                    String result = " is " + session.apply(bot, action);
                    return result.endsWith(".") ? result : result + ".";
                });
            }
            case "rename", "resetname" -> {
                boolean rename = verb.equals("rename");
                String name = rename ? order.value() : BotRegistry.defaultName(registry.binding(owner, id));
                yield reportRename(registry.renameAsync(owner, id, rename ? name : null), name, privateFailure);
            }
            case "mine" -> {
                var step = new Step("mine_iron", "pointed", Integer.parseInt(order.value()));
                yield (targets.size() > 1 ? "" : registry.displayName(owner, id) + " · ") + skill.apply(targets, step);
            }
            case "bridge" -> {
                String builder = registry.displayName(owner, id);
                yield (targets.size() > 1 ? "Only " + builder + " will build. Confirm individually. " : builder + " · ")
                        + skill.apply(List.of(id), new Step("bridge", "pointed", Integer.parseInt(order.value())));
            }
            case "deliver" -> each(registry, owner, targets,
                    bot -> " · " + skill.apply(List.of(bot), new Step("deliver", "owner", 0)));
            case "confirm" -> registry.displayName(owner, id) + " · " + skill.apply(List.of(id), new Step("confirm", "", 0));
            default -> throw new IllegalArgumentException(Order.help(""));
        };
    }

    /** Selection is already authorized. A local refusal by one body must not block another stop. */
    private static String each(BotRegistry registry, UUID owner, List<BotId> targets, Function<BotId, String> action) {
        var receipts = new ArrayList<String>();
        boolean accepted = false;
        for (var bot : targets) {
            String name = "Companion";
            try {
                name = registry.displayName(owner, bot);
                receipts.add(name + action.apply(bot));
                accepted = true;
            } catch (IllegalArgumentException refused) {
                if (targets.size() == 1) throw refused;
                receipts.add(name + " · " + refused.getMessage());
            }
        }
        var result = receipts.size() <= 8 ? String.join("\n", receipts)
                : "Processed " + targets.size() + " companions. Check /minebot bot status for details.";
        if (!accepted) throw new IllegalArgumentException(result);
        return result;
    }

}
