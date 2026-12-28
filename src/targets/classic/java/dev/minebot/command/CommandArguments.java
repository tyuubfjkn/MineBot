package dev.minebot.command;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import com.mojang.brigadier.arguments.StringArgumentType;

final class CommandArguments {
    private CommandArguments() {}

    static SuggestionProvider<CommandSourceStack> suggestions(String op) {
        return (context, builder) -> MineBotCommand.suggest(context.getSource(), op, builder);
    }

    static ArgumentType<String> tail() { return StringArgumentType.greedyString(); }
}
