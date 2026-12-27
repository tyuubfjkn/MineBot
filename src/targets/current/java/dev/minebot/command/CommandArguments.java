package dev.minebot.command;

import com.mojang.brigadier.arguments.ArgumentType;
import net.minecraft.commands.arguments.StringArgument;

final class CommandArguments {
    private CommandArguments() {}

    static ArgumentType<String> tail() { return StringArgument.greedyString(); }
}
