package dev.minebot.command;

import dev.minebot.bot.BotId;
import dev.minebot.bot.BotRegistry;
import dev.minebot.task.Step;
import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/** The old envelope must resolve to a fixed action without having a model callback available. */
final class LegacyRoute {
    static String route(BotRegistry registry, UUID owner, String tail,
                        BiFunction<BotId, AiCommand.SessionAction, String> session,
                        BiFunction<List<BotId>, Step, String> skill, BiFunction<BotId, String[], String> skin) {
        return route(registry, owner, tail, session, skill, skin, ignored -> {});
    }

    static String route(BotRegistry registry, UUID owner, String tail,
                        BiFunction<BotId, AiCommand.SessionAction, String> session,
                        BiFunction<List<BotId>, Step, String> skill, BiFunction<BotId, String[], String> skin,
                        Consumer<String> errors) {
        var order = Order.legacy(tail);
        return AiCommand.apply(registry, owner, order, registry.resolve(owner, order.selector()), session, skill, skin, errors);
    }
}
