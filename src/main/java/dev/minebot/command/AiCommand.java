package dev.minebot.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import dev.minebot.MineBot;
import dev.minebot.bot.BotId;
import dev.minebot.bot.BotRegistry;
import dev.minebot.bot.SessionManager;
import dev.minebot.carpet.CarpetBody;
import dev.minebot.display.StatusText;
import dev.minebot.mixin.ListenerConnection;
import dev.minebot.model.IntentInput;
import dev.minebot.skill.Deliver;
import dev.minebot.skin.SkinCatalog;
import dev.minebot.skin.SkinService;
import dev.minebot.survival.LawPolicy;
import dev.minebot.survival.Needs;
import dev.minebot.survival.Vitals;
import dev.minebot.task.SupplyPause;
import dev.minebot.task.Step;
import dev.minebot.team.Dispatcher;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

public final class AiCommand {
    enum SessionAction { JOIN, LEAVE, STATUS, STOP, WAIT, RESUME, FOLLOW, RETURN, RETREAT }

    private AiCommand() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("ai")
                .executes(ctx -> command(ctx, ""))
                .then(Commands.argument("tail", StringArgument.greedyString())
                        .executes(ctx -> command(ctx, StringArgument.getString(ctx, "tail")))));
    }

    private static int command(CommandContext<CommandSourceStack> context, String tail) {
        var stack = context.getSource();
        var player = stack.getPlayer();
        // withEntity (including execute as) can change the caller entity without changing the sender.
        // In 26.4 withSource returns the original stack only for the identical underlying CommandSource.
        if (player == null || stack.withSource(player.commandSource()) != stack
                || !(context.getInput().equals("ai") || context.getInput().startsWith("ai "))) return 0;
        return dispatch(player, tail);
    }

    public static int dispatch(ServerPlayer source, String tail) {
        var server = source.level().getServer();
        if (!server.isSameThread() || CarpetBody.fake(source)
                || server.getPlayerList().getPlayer(source.getUUID()) != source || source.isRemoved()
                || source.hasDisconnected() || source.connection == null || source.connection.player != source
                || !source.connection.isAcceptingMessages()) return 0;
        var connection = ((ListenerConnection) source.connection).minebot$connection();
        if (CarpetBody.fakeConnection(connection)) return 0;
        boolean local = MineBot.integrated(server);
        if (!local && (!server.usesAuthentication() || connection.isMemoryConnection())) return 0;
        try {
            if (local) {
                if (!connection.isMemoryConnection() || !LocalOrder.consume(source.getUUID(), tail)) return 0;
                if (!MineBot.localOwner(source))
                    throw new IllegalArgumentException("Use MineBot as the original host in the Survival Overworld.");
                if (MineBot.handleLocal(source, tail)) return 1;
            }
            var manager = MineBot.sessions(server).orElseThrow(() -> new IllegalArgumentException(
                    "Companions are unavailable. Check the server registration."));
            UUID owner = source.getUUID();
            long generation = manager.generation();
            // Callbacks may run on the profile writer. Only the server can resolve the original caller.
            Consumer<String> notifyCaller = message -> server.execute(() -> {
                if (server.isSameThread() && MineBot.sessions(server).orElse(null) == manager
                        && generation == manager.generation() && (!local || MineBot.localOwner(source))
                        && server.getPlayerList().getPlayer(owner) == source && !source.isRemoved()
                        && !source.hasDisconnected() && source.connection.isAcceptingMessages())
                    source.sendSystemMessage(Component.literal(message));
            });
            respond(privateFailure -> manager.stats().command(() -> route(manager.registry(), owner, tail,
                    (id, action) -> session(manager, owner, id, action),
                    (ids, step) -> {
                        if (ids.size() > 1) {
                            if (!step.action().equals("mine_iron")) throw single();
                            return manager.runner().mineTogether(owner, ids, step.count());
                        }
                        return step.action().equals("confirm") ? manager.runner().confirm(owner, ids.getFirst())
                                : manager.runner().issue(owner, ids.getFirst(), step);
                    },
                    (targets, input) -> natural(manager, owner, targets, input),
                    (id, words) -> skin(manager.skins(), id, words, privateFailure), privateFailure)),
                    result -> source.sendSystemMessage(Component.literal(result)), notifyCaller);
            return 1;
        } catch (IllegalArgumentException rejected) {
            source.sendSystemMessage(Component.literal(rejected.getMessage()));
            return 0;
        }
    }

    /** In-process emergency stop uses the same authorization, per-body errors and delivery receipts. */
    public static String stop(SessionManager manager, UUID owner, List<BotId> targets) {
        return each(manager.registry(), owner, targets, id -> " is " + session(manager, owner, id, SessionAction.STOP));
    }

    private static String session(SessionManager manager, UUID owner, BotId id, SessionAction action) {
        switch (action) {
            case JOIN -> manager.join(owner, id);
            case LEAVE -> manager.leave(owner, id);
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
                    if (preview != null) return "awaiting confirmation. " + preview;
                }
                String model = action == SessionAction.STATUS
                        ? manager.model().status(owner).map(text -> " · Model · " + text).orElse("") : "";
                var bot = manager.body(id).orElse(null);
                if (bot != null) {
                    var slot = manager.task(id).orElseThrow();
                    var vitals = Vitals.read(bot);
                    var gaps = Needs.observe(bot, vitals, slot.pause().map(SupplyPause::gaps).orElse(Map.of()));
                    return "online · " + StatusText.details(slot, vitals, manager.guard().alert(id).name())
                            + manager.requests().status(slot)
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

    private static String natural(SessionManager manager, UUID owner, List<BotId> targets, IntentInput input) {
        var local = new LinkedHashMap<BotId, Step>();
        var ids = targets.iterator();
        for (var role : input.roles().keySet()) {
            var id = ids.next();
            input.local(role).ifPresent(step -> local.put(id, step));
        }
        var receipts = new ArrayList<String>();
        if (!local.isEmpty()) {
            receipts.add(each(manager.registry(), owner, List.copyOf(local.keySet()), id -> {
                String action = local.get(id).action();
                if (action.equals("explain")) {
                    var slot = manager.task(id).orElseThrow(() -> new IllegalArgumentException("Companion is offline."));
                    return " · " + slot.status() + manager.requests().status(slot);
                }
                var hold = action.equals("stop") ? SessionAction.STOP : SessionAction.WAIT;
                return " is " + session(manager, owner, id, hold);
            }));
        }
        if (local.size() < targets.size()) {
            try {
                var tickets = new Dispatcher(manager).dispatch(owner, targets, input);
                for (var id : tickets.keySet()) {
                    var slot = manager.task(id).orElseThrow();
                    receipts.add(manager.registry().displayName(owner, id) + " · Request pending. "
                            + (slot.active().isPresent() ? "Still following you." : "Waiting here while I check the order."));
                }
            } catch (IllegalArgumentException rejected) {
                if (local.isEmpty()) throw rejected;
                receipts.add(rejected.getMessage());
            }
        }
        return String.join("\n", receipts);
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

    static String skin(SkinService skins, BotId id, String[] words, Consumer<String> privateFailure) {
        return switch (words[1]) {
            case "list" -> {
                var names = skins.list();
                yield names.isEmpty() ? "No custom skins configured." : "Available skins · " + String.join(", ", names);
            }
            case "set" -> {
                skins.select(id, words[2], () -> privateFailure.accept(SAVE_FAILED));
                yield "Checking skin for next join. Use {skin status} for the result.";
            }
            case "reset" -> {
                reportFailure(skins.resetAsync(id), privateFailure);
                yield "Saving default skin for next join. Use {skin status} for the result.";
            }
            default -> skins.status(id);
        };
    }

    static String route(BotRegistry registry, UUID owner, String tail,
                        BiFunction<BotId, SessionAction, String> session, BiFunction<List<BotId>, Step, String> skill,
                        BiFunction<List<BotId>, IntentInput, String> natural, BiFunction<BotId, String[], String> skin) {
        return route(registry, owner, tail, session, skill, natural, skin, ignored -> {});
    }

    static String route(BotRegistry registry, UUID owner, String tail,
                        BiFunction<BotId, SessionAction, String> session, BiFunction<List<BotId>, Step, String> skill,
                        BiFunction<List<BotId>, IntentInput, String> natural, BiFunction<BotId, String[], String> skin,
                        Consumer<String> privateFailure) {
        Envelope envelope = Envelope.parse(tail);
        var targets = registry.resolve(owner, envelope.selector());
        String selector = Normalizer.normalize(envelope.selector(), Normalizer.Form.NFKC);
        boolean group = selector.contains(",") || selector.equalsIgnoreCase("all");
        BotId id = targets.getFirst();
        String message = envelope.message();
        String[] words = message.split(" +");
        if (words[0].equalsIgnoreCase("attack")) throw new IllegalArgumentException(LawPolicy.NO_COMBAT);
        if (words[0].equalsIgnoreCase("skin")) {
            if (group) throw single();
            boolean query = words.length == 2 && (words[1].equals("list")
                    || words[1].equals("status") || words[1].equals("reset"));
            boolean set = words.length == 3 && words[1].equals("set") && SkinCatalog.valid(words[2]);
            if (!words[0].equals("skin") || !query && !set)
                throw new IllegalArgumentException("Use {skin list}, {skin status}, {skin reset} or {skin set Name}.");
            return registry.displayName(owner, id) + " · " + skin.apply(id, words);
        }
        // A full sentence can start with a fixed verb. Only a complete authorized phrase may
        // leave local routing. Misspellings and malformed arguments still get the specific usage.
        if (words.length > 1 || !words[0].matches("[a-z]+")) {
            var input = Dispatcher.input(registry, owner, targets, message);
            if (!input.requiresClarification()) return natural.apply(targets, input);
        }
        switch (words[0]) {
            case "join", "leave", "status", "stop", "wait", "resume", "follow", "return", "retreat" -> {
                if (words.length != 1) throw usage(words[0]);
                var action = SessionAction.valueOf(words[0].toUpperCase(Locale.ROOT));
                if (group && (action == SessionAction.JOIN || action == SessionAction.RESUME)) throw single();
                return each(registry, owner, targets, bot -> {
                    String result = " is " + session.apply(bot, action);
                    return result.endsWith(".") ? result : result + ".";
                });
            }
            case "rename", "resetname" -> {
                if (group) throw single();
                boolean rename = words[0].equals("rename");
                if (words.length != (rename ? 2 : 1)) throw usage(rename ? "rename NewName" : "resetname");
                // A fast writer failure can disable routing immediately after the edit is accepted.
                String name = rename ? Normalizer.normalize(words[1], Normalizer.Form.NFKC)
                        : BotRegistry.defaultName(registry.binding(owner, id));
                reportFailure(registry.renameAsync(owner, id, rename ? name : null), privateFailure);
                return "Companion name set to " + name + ". Saving profile.";
            }
            case "mine" -> {
                if (words.length != 3 || !words[1].equals("iron") || !words[2].matches("[1-8]"))
                    throw new IllegalArgumentException("Use {mine iron N} with a count from 1 to 8.");
                var step = new Step("mine_iron", "pointed", Integer.parseInt(words[2]));
                return (targets.size() > 1 ? "" : registry.displayName(owner, id) + " · ") + skill.apply(targets, step);
            }
            case "bridge" -> {
                if (words.length != 2 || !words[1].matches("[1-5]"))
                    throw new IllegalArgumentException("Use {bridge N} with a length from 1 to 5.");
                String builder = registry.displayName(owner, id);
                return (targets.size() > 1 ? "Only " + builder + " will build. Confirm individually. " : builder + " · ")
                        + skill.apply(List.of(id), new Step("bridge", "pointed", Integer.parseInt(words[1])));
            }
            case "deliver" -> {
                if (words.length != 1) throw usage("deliver");
                return each(registry, owner, targets,
                        bot -> " · " + skill.apply(List.of(bot), new Step("deliver", "owner", 0)));
            }
            case "confirm" -> {
                if (group) throw single();
                if (words.length != 1) throw usage(words[0]);
                return registry.displayName(owner, id) + " · " + skill.apply(List.of(id), new Step("confirm", "", 0));
            }
            default -> throw new IllegalArgumentException("Unclear natural language order. Try {follow} or {stop}.");
        }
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
        var result = String.join("\n", receipts);
        if (!accepted) throw new IllegalArgumentException(result);
        return result;
    }

    private static IllegalArgumentException single() {
        return new IllegalArgumentException("Name one companion for this command.");
    }

    private static IllegalArgumentException usage(String command) {
        return new IllegalArgumentException("Use {" + command + "}.");
    }
}
