package dev.minebot.command;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.commands.arguments.StringArgument;

final class CommandArguments {
    private CommandArguments() {}

    static SuggestionProvider<CommandSourceStack> suggestions(String op) {
        return SuggestionProviders.serverOnly((server, ctx, builder) ->
                ctx.getSource().entity() instanceof ServerPlayer player
                        ? MineBotCommand.suggest(player.createCommandSourceStack(), op, builder)
                        : builder.buildFuture());
    }

    static ArgumentType<String> tail() { return StringArgument.greedyString(); }
}
