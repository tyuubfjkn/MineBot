package dev.minebot.command;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;

final class CommandArguments {
    private CommandArguments() {}

    static ArgumentType<String> tail() { return StringArgumentType.greedyString(); }
}
