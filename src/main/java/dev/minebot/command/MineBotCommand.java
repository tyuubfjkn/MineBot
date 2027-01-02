package dev.minebot.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import dev.minebot.MineBot;
import dev.minebot.bot.BotId;
import dev.minebot.bot.BotRegistry;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.Order.Syntax;
import dev.minebot.mixin.ListenerConnection;
import dev.minebot.panel.PanelServer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Operations always occupy the first position, including when a companion is named stop. */
public final class MineBotCommand {
    private static final Set<String> OFFLINE_OK = Set.of("status", "stop", "leave", "join", "rename", "resetname", "skin");
    private static final int PAGE = 8;
    // Respawn replaces the player, but the original connection keeps its single hint.
    private static final Set<Connection> HINTED =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    private MineBotCommand() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var root = LiteralArgumentBuilder.<CommandSourceStack>literal("minebot").executes(ctx -> command(ctx, false));
        // Literal children are cached at login. Recheck the caller and current roster on every Tab.
        // Order.parse still owns the entire grammar, including the unknown-operation help path.
        root.then(RequiredArgumentBuilder.<CommandSourceStack, String>argument("operation", CommandArguments.tail())
                .suggests(CommandArguments.suggestions()).executes(ctx -> command(ctx, false)));
        dispatcher.register(root);
        AiCommand.register(dispatcher);
    }

    static int command(CommandContext<CommandSourceStack> ctx, boolean legacy) {
        var stack = ctx.getSource();
        String raw = ctx.getInput();
        String root = legacy ? "ai" : "minebot";
        if (!(raw.equals(root) || raw.startsWith(root + " "))) return 0;
        String tail = raw.length() == root.length() ? "" : raw.substring(root.length() + 1);
        var player = stack.getPlayer();
        if (player == null) {
            if (legacy || !CommandAccess.directConsole(stack)) return 0;
            try {
                var order = Order.parse(tail);
                if (!order.operation().equals("limit") || order.selector().isEmpty())
                    throw new IllegalArgumentException(Order.help("limit"));
                var server = stack.getServer();
                var manager = MineBot.sessions(server).orElseThrow(MineBotCommand::unavailable);
                Consumer<String> notify = text -> stack.sendSuccess(() -> Component.literal(text), false);
                notify.accept(limit(server, null, manager, order, notify));
                return 1;
            } catch (IllegalArgumentException denied) {
                stack.sendFailure(Component.literal(denied.getMessage()));
                return 0;
            }
        }
        if (stack.withSource(player.commandSource()) != stack) return 0;
        return dispatch(player, root, tail);
    }

    public static int dispatch(ServerPlayer player, String tail) {
        return dispatch(player, "minebot", tail);
    }

    static int dispatch(ServerPlayer player, String root, String tail) {
        if (!CommandAccess.eligible(player)) return 0;
        var server = player.level().getServer();
        boolean local = MineBot.integrated(server);
        if (local && !LocalOrder.consume(player.getUUID(), tail.isEmpty() ? root : root + " " + tail)) return 0;
        try {
            Order order = root.equals("ai") ? Order.legacy(tail) : Order.parse(tail);
            var syntax = order.syntax(root, tail);
            Consumer<String> accepted = message -> {
                if (syntax != Syntax.CURRENT && HINTED.add(((ListenerConnection) player.connection).minebot$connection())) {
                    String op = order.operation().equals("limit") && order.selector().isEmpty() ? "status" : order.operation();
                    message += "\nNew syntax · " + menu(player).usage(op);
                }
                tell(player, message);
            };
            if (order.operation().equals("help")) {
                accepted.accept(menu(player).help(order.value()));
                return 1;
            }
            if (local && MineBot.handleLocal(player, order, accepted,
                    manager -> execute(player, manager, order, syntax, accepted))) return 1;
            var manager = MineBot.sessions(server).orElseThrow(MineBotCommand::unavailable);
            return execute(player, manager, order, syntax, accepted);
        } catch (Order.Usage syntax) {
            tell(player, root.equals("ai") ? syntax.getMessage() : menu(player).syntaxError(syntax.topic));
            return 0;
        } catch (IllegalArgumentException denied) {
            tell(player, denied.getMessage());
            return 0;
        }
    }

    /** Local Esc is an in-process emergency brake. It cannot submit any other order. */
    public static void emergency(ServerPlayer player) {
        if (!MineBot.localOwner(player)) return;
        if (MineBot.cancelLocalJoin(player)) {
            tell(player, "Companion request cancelled.");
            return;
        }
        MineBot.sessions(player.level().getServer()).ifPresent(manager ->
                execute(player, manager, Order.parse("stop all"), Syntax.CURRENT, text -> tell(player, text)));
    }

    private static IllegalArgumentException unavailable() {
        return new IllegalArgumentException("Companions unavailable. Check the world registration.");
    }

    private static void tell(ServerPlayer player, String text) {
        player.sendSystemMessage(Component.literal(text));
    }

    private static int execute(ServerPlayer player, SessionManager manager, Order order,
                               Syntax syntax, Consumer<String> accepted) {
        var server = player.level().getServer();
        if (!CommandAccess.eligible(player) || MineBot.sessions(server).orElse(null) != manager) return 0;
        long generation = manager.generation();
        Consumer<String> notify = message -> server.execute(() -> {
            if (server.isSameThread() && MineBot.sessions(server).orElse(null) == manager
                    && generation == manager.generation() && CommandAccess.eligible(player)) tell(player, message);
        });
        try {
            AiCommand.respond(feedback -> manager.stats().command(() ->
                    route(player, manager, order, syntax, feedback)), accepted, notify);
            return 1;
        } catch (IllegalArgumentException denied) {
            tell(player, denied.getMessage());
            return 0;
        }
    }

    private static String route(ServerPlayer source, SessionManager manager, Order order,
                                Syntax syntax, Consumer<String> feedback) {
        var owner = source.getUUID();
        var registry = manager.registry();
        String op = order.operation();
        switch (op) {
            case "limit" -> {
                // Only the old bare limit is a personal query without administrative authority.
                if (syntax == Syntax.FLAT && order.selector().isEmpty()) return quota(registry, owner);
                return limit(source.level().getServer(), source, manager, order, feedback);
            }
            case "model" -> { return model(source, manager, order); }
            case "work" -> { return work(source, manager, order); }
            case "create" -> { return manager.create(source, order.selector()); }
            case "join" -> {
                if (manager.local() && registry.roster(owner).isEmpty() && order.targets("MineBot"))
                    return manager.create(source, "MineBot");
            }
            case "skin" -> {
                if (order.setting().equals("list") && order.selector().isEmpty()) {
                    if (registry.roster(owner).isEmpty() && !registry.canCreate(owner)) throw unavailable();
                    return AiCommand.skin(manager.skins(), null, new String[]{"skin", "list"}, feedback);
                }
            }
            case "rename", "resetname" -> {
                if (manager.local()) {
                    var matches = registry.localRoster(owner).entrySet().stream()
                            .filter(e -> order.targets(e.getValue())).toList();
                    if (matches.size() == 1 && manager.state(matches.getFirst().getKey()) == SessionManager.State.OFFLINE) {
                        var id = matches.getFirst().getKey();
                        if (registry.frozen(owner, id)) throw frozen();
                        var name = op.equals("rename") ? order.value() : null;
                        return AiCommand.reportRename(registry.renameLocal(owner, id, name), name, feedback);
                    }
                }
            }
        }
        if (order.stopping() && order.all()) manager.cancelAdmissions(owner);
        if (op.equals("status")) return status(manager, owner, order);
        var registered = order.withoutRegistration(manager.registering(owner));
        var ids = registered.selector().isEmpty() ? List.<BotId>of() : select(manager, owner, registered);
        if (registered != order) {
            manager.cancelRegistration(owner);
            if (ids.isEmpty()) return "Pending registration and join cancelled.";
        }
        if (ids.isEmpty()) {
            if (order.stopping()) return "No active companions. Pending joins cancelled.";
            if (op.equals("join")) throw new IllegalArgumentException("No available registrations. Check /minebot bot status.");
            throw new IllegalArgumentException("No available companions. Use /minebot bot join <name>.");
        }
        // A stalled AI run sends a fresh decision on resume. The old /ai root is fixed-actions only.
        if (syntax == Syntax.AI && op.equals("resume") && manager.agents().assigned(ids.getFirst()))
            throw new IllegalArgumentException(Order.help("resume"));
        if (op.equals("talk")) return manager.agents().talk(owner, ids, order.value());
        if (op.equals("join")) {
            for (var id : ids) manager.queueJoin(owner, id);
            return ids.size() == 1 ? registry.displayName(owner, ids.getFirst())
                    + (manager.body(ids.getFirst()).isPresent() ? " is already online." : " is joining.")
                    : "Checked " + ids.size() + " companions. Pending joins run in registration order.";
        }
        return AiCommand.fixed(manager, owner, order, ids, feedback);
    }

    private static IllegalArgumentException frozen() {
        return new IllegalArgumentException("Companion frozen. Check /minebot bot status.");
    }

    /** Explicit lists validate as a whole. "all" selects only actors applicable to this operation. */
    static List<BotId> select(SessionManager manager, UUID owner, Order order) {
        var registry = manager.registry();
        boolean all = order.all();
        String op = order.operation();
        var candidates = all ? registry.roster(owner) : registry.resolve(owner, order.selector());
        var selected = new ArrayList<BotId>();
        for (var id : candidates) {
            if (registry.frozen(owner, id) && !order.stopping()) {
                if (all) continue;
                throw frozen();
            }
            try {
                registry.binding(owner, id);
                if (op.equals("join")) manager.checkJoin(owner, id);
            } catch (IllegalArgumentException unavailable) {
                if (all) continue;
                throw unavailable;
            }
            if (!OFFLINE_OK.contains(op)) {
                var body = manager.body(id).orElse(null);
                var currentOwner = manager.owner(id).orElse(null);
                if (body == null || !body.isAlive() || currentOwner == null) {
                    if (all) continue;
                    throw new IllegalArgumentException("Companion is offline. Use /minebot bot join <name>.");
                }
                if (requiresSameDimension(op) && currentOwner.level() != body.level()) {
                    if (all) continue;
                    throw new IllegalArgumentException("Companion is in " + body.level().dimension().identifier()
                            + ". Meet in the same dimension first.");
                }
            }
            selected.add(id);
        }
        return List.copyOf(selected);
    }

    private static String status(SessionManager manager, UUID owner, Order order) {
        var registry = manager.registry();
        var roster = registry.roster(owner);
        var ids = order.all() ? roster : registry.resolve(owner, order.selector());
        int page = order.value().isEmpty() ? 1 : Integer.parseInt(order.value());
        int pages = Math.max(1, (ids.size() + PAGE - 1) / PAGE);
        if (page > pages) throw new IllegalArgumentException("Page out of range. Pages 1.." + pages + ".");
        var lines = new ArrayList<String>();
        if (order.all()) {
            long online = roster.stream().filter(id -> manager.state(id) == SessionManager.State.ONLINE).count();
            lines.add("Online " + online + " · " + quota(registry, owner) + " · Page " + page + "/" + pages);
        }
        int from = (page - 1) * PAGE;
        int to = order.all() ? Math.min(from + PAGE, ids.size()) : ids.size();
        for (var id : ids.subList(from, to)) {
            try {
                var name = registry.displayName(owner, id);
                lines.add(name + " is " + AiCommand.session(manager, owner, id, AiCommand.SessionAction.STATUS));
            } catch (IllegalArgumentException unavailable) {
                String name = manager.local() ? registry.localRoster(owner).getOrDefault(id, "Companion") : "Companion";
                lines.add(name + " · Unavailable. Check identity or saved data.");
            }
        }
        if (page < pages && order.all()) lines.add("/minebot bot status all " + (page + 1));
        if (ids.isEmpty() && registry.canCreate(owner) && registry.limit(owner) > 0) lines.add("Use /minebot bot create <name>.");
        return String.join("\n", lines);
    }

    private static String quota(BotRegistry registry, UUID owner) {
        int count = registry.roster(owner).size();
        int max = registry.limit(owner);
        return "Registered " + count + " / " + max + " · Frozen " + Math.max(0, count - max)
                + " · Available " + Math.max(0, max - count);
    }

    private static IllegalArgumentException adminRequired() {
        return new IllegalArgumentException("Limit administrator required. Use /minebot bot status for your own slots.");
    }

    private static String limit(MinecraftServer server, ServerPlayer caller, SessionManager manager,
                                Order order, Consumer<String> feedback) {
        var registry = manager.registry();
        if (caller != null && !CommandAccess.administrator(caller, registry)) throw adminRequired();
        if (caller != null && order.selector().isEmpty()) return quota(registry, caller.getUUID());
        var owner = CommandAccess.subject(server, registry, order.selector());
        String name = order.selector() + " · ";
        if (order.value().isEmpty()) return name + quota(registry, owner);
        Integer value = order.value().equals("reset") ? null : Integer.valueOf(order.value());
        manager.changeLimit(owner, value).whenCompleteAsync((ignored, failure) -> {
            if (MineBot.sessions(server).orElse(null) == manager)
                feedback.accept(failure == null ? name + quota(registry, owner)
                        : "Limit not saved. Previous limit still applies. Check world storage.");
        }, server);
        return "Saving registration limit for " + order.selector() + "…";
    }

    private static String work(ServerPlayer player, SessionManager manager, Order order) {
        var zone = manager.workZone();
        if (!manager.local() && order.setting().equals("status")) return zone.dedicatedStatus(player);
        requireLocal(player, manager);
        return switch (order.setting()) {
            case "preview" -> zone.preview(player) + "\n/minebot config work confirm";
            case "confirm" -> {
                zone.confirm(player);
                yield zone.status(player);
            }
            case "off" -> {
                zone.revoke();
                yield "Work area closed.";
            }
            default -> zone.status(player);
        };
    }

    private static void requireLocal(ServerPlayer player, SessionManager manager) {
        if (!manager.local() || !MineBot.localOwner(player))
            throw new IllegalArgumentException("Only the original local host can change these settings.");
    }

    private static String model(ServerPlayer player, SessionManager manager, Order order) {
        if (!manager.local() && order.setting().equals("status"))
            return manager.model().dedicatedStatus(player.getUUID(), manager.agents().interval()).orElseThrow(() ->
                    new IllegalArgumentException("Ask the server owner about the model connection."));
        requireLocal(player, manager);
        return switch (order.setting()) {
            case "setup" -> {
                PanelServer.openSetup(player);
                yield "Only enter the key in the local setup window. Talk messages go to your chosen provider.";
            }
            case "test" -> {
                manager.testModel(player);
                yield "Testing the model. This request can be billed.";
            }
            case "interval" -> {
                manager.agents().interval(Integer.parseInt(order.value()));
                yield manager.modelStatus(player);
            }
            case "limit" -> {
                manager.modelLimit(player, Integer.parseInt(order.value()));
                yield manager.modelStatus(player);
            }
            case "off" -> {
                manager.disableModel(player);
                yield "Model off. Session usage retained.";
            }
            default -> manager.modelStatus(player);
        };
    }

    private static CommandMenu menu(ServerPlayer player) {
        var server = player.level().getServer();
        var manager = MineBot.sessions(server).orElse(null);
        var registry = manager == null ? null : manager.registry();
        var owner = player.getUUID();
        boolean local = MineBot.integrated(server);
        return CommandMenu.forPlayer(registry, owner, local, CommandAccess.administrator(player, registry),
                manager == null ? local && MineBot.localJoinPending(player) : manager.registering(owner) != null,
                new CommandMenu.ModelAccess(manager != null && manager.model().status(owner).isPresent(),
                        manager != null && manager.model().allowed(owner)),
                id -> manager.body(id).filter(ServerPlayer::isAlive).isPresent(),
                id -> manager.body(id).filter(bot -> bot.level() == player.level()).isPresent());
    }

    static CompletableFuture<Suggestions> suggest(CommandSourceStack stack, SuggestionsBuilder original) {
        var server = stack.getServer();
        if (!server.isSameThread()) return original.buildFuture();
        var player = stack.getPlayer();
        boolean console = player == null && CommandAccess.directConsole(stack);
        if (!console && (player == null || stack.withSource(player.commandSource()) != stack
                || !CommandAccess.eligible(player))) return original.buildFuture();
        var manager = MineBot.sessions(server).orElse(null);
        var registry = manager == null ? null : manager.registry();
        boolean local = MineBot.integrated(server);
        var menu = console ? new CommandMenu(List.of("limit"), false, false) : menu(player);
        String tail = original.getRemaining();
        int split = tail.indexOf(' ');
        if (split < 0) return complete(original, 0, menu.groups());
        String op = tail.substring(0, split);
        if (!menu.groups().contains(op)) return original.buildFuture();
        int offset = skipSpaces(tail, split);
        if (Order.CHILDREN.containsKey(op)) {
            var children = menu.children(op);
            split = tail.indexOf(' ', offset);
            if (split < 0) return complete(original, offset, children);
            op = tail.substring(offset, split);
            if (!children.contains(op)) return original.buildFuture();
            offset = skipSpaces(tail, split);
        }
        original = original.createOffset(original.getStart() + offset);
        String raw = original.getRemaining();
        int cursor = raw.lastIndexOf(' ') + 1;
        String[] args = raw.split(" +", 4);
        int arg = args.length - 1;
        var items = new ArrayList<String>();
        if (op.equals("limit")) {
            if (arg == 0) items.addAll(CommandAccess.names(server));
            if (arg == 1) items.addAll(List.of("0", "1", "2", "255", "reset"));
        } else if (op.equals("help") && arg == 0) {
            items.addAll(menu.groups());
        } else if (op.equals("model") || op.equals("work")) {
            if (arg == 0) items.addAll(local ? op.equals("work") ? Order.WORK : Order.MODEL : List.of("status"));
        } else if (op.equals("skin") && arg == 0) {
            items.addAll(menu.hasUsableCompanions() ? Order.SKIN : List.of("list"));
        } else if (op.equals("skin") && arg == 2 && args[0].equals("set") && manager != null) {
            if (menu.hasUsableCompanions())
                items.addAll(manager.skins().list());
        } else if (op.equals("mine") && arg == 1) {
            items.add("iron");
        } else if (!op.equals("create") && !op.equals("help") && (op.equals("skin")
                ? arg == 1 && Order.SKIN.contains(args[0]) && !args[0].equals("list") : arg == 0)) {
            boolean single = Order.SINGLE.contains(op);
            if (!single) cursor = Math.max(cursor, raw.lastIndexOf(',') + 1);
            if (local && op.equals("join") && (registry == null || registry.roster(player.getUUID()).isEmpty()))
                items.add("MineBot");
            if (registry != null) {
                UUID owner = player.getUUID();
                for (var id : registry.roster(owner)) {
                    if (!op.equals("status") && registry.frozen(owner, id)) continue;
                    if (!OFFLINE_OK.contains(op)) {
                        var body = manager.body(id).orElse(null);
                        if (body == null || !body.isAlive() || requiresSameDimension(op) && body.level() != player.level()) continue;
                    }
                    try {
                        items.add(registry.displayName(owner, id));
                    } catch (IllegalArgumentException unavailable) {
                        if (local && (op.equals("rename") || op.equals("resetname"))) {
                            var alias = registry.localRoster(owner).get(id);
                            if (alias != null) items.add(alias);
                        }
                    }
                }
                if (!single && !items.isEmpty() && !raw.contains(",")) items.add("all");
            }
        }
        return complete(original, cursor, items);
    }

    private static boolean requiresSameDimension(String op) {
        return !op.equals("talk") && !op.equals("wait");
    }

    private static int skipSpaces(String text, int offset) {
        while (offset < text.length() && text.charAt(offset) == ' ') offset++;
        return offset;
    }

    static CompletableFuture<Suggestions> complete(SuggestionsBuilder original, int cursor, List<String> values) {
        var builder = original.createOffset(original.getStart() + cursor);
        String prefix = BotRegistry.key(builder.getRemaining());
        for (String value : values) if (BotRegistry.key(value).startsWith(prefix)) builder.suggest(value);
        return builder.buildFuture();
    }
}
