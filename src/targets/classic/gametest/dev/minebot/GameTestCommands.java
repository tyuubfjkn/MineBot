package dev.minebot;

import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.Commands;
import net.minecraft.gametest.framework.GameTestHelper;

final class GameTestCommands {
    private GameTestCommands() {}

    static com.mojang.brigadier.suggestion.Suggestions suggestions(net.minecraft.server.level.ServerPlayer actor,
                                                                  String input) {
        var server = actor.level().getServer();
        var commands = server.getCommands().getDispatcher();
        return commands.getCompletionSuggestions(commands.parse(input, server.createCommandSourceStack())).join();
    }

    static CommandBuildContext validationContext(GameTestHelper test) {
        return Commands.createValidationContext(test.getLevel().registryAccess());
    }
}
