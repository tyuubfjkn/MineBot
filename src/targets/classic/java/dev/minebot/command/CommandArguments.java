package dev.minebot.command;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import com.mojang.brigadier.arguments.StringArgumentType;

final class CommandArguments {
    private CommandArguments() {}

    static SuggestionProvider<CommandSourceStack> gameModeTargets() {
        return (ctx, builder) -> GameModeTargets.suggest(ctx.getSource().getServer(),
                ctx.getSource().getOnlinePlayerNames(), builder);
    }

    static SuggestionProvider<CommandSourceStack> suggestions() {
        return (context, builder) -> MineBotCommand.suggest(context.getSource(), builder);
    }

    static ArgumentType<Integer> number(int low, int high) {
        return com.mojang.brigadier.arguments.IntegerArgumentType.integer(low, high);
    }

    static ArgumentType<String> tail() { return StringArgumentType.greedyString(); }
}
