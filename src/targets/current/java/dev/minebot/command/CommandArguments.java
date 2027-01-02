package dev.minebot.command;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.commands.arguments.StringArgument;

final class CommandArguments {
    private CommandArguments() {}

    static SuggestionProvider<CommandSourceStack> gameModeTargets() {
        return SuggestionProviders.serverOnly((server, ctx, builder) ->
                GameModeTargets.suggest(server, ctx.getSource().onlinePlayerNames(), builder));
    }

    static SuggestionProvider<CommandSourceStack> suggestions() {
        return SuggestionProviders.serverOnly((server, ctx, builder) ->
                ctx.getSource() instanceof net.minecraft.commands.ServerPlayerSuggestionContext source
                        && source.server() == server && source.entity() instanceof ServerPlayer player
                        ? MineBotCommand.suggest(player.createCommandSourceStack(), builder)
                        : builder.buildFuture());
    }

    static ArgumentType<Integer> number(int low, int high) {
        return net.minecraft.commands.arguments.IntegerArgument.integer(low, high);
    }

    static ArgumentType<String> tail() { return StringArgument.greedyString(); }
}
