package dev.minebot;

import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.Commands;
import net.minecraft.gametest.framework.GameTestHelper;

final class GameTestCommands {
    private GameTestCommands() {}

    static com.mojang.brigadier.suggestion.Suggestions suggestions(net.minecraft.server.level.ServerPlayer actor,
                                                                  String input) {
        var server = actor.level().getServer();
        var context = new net.minecraft.commands.ServerPlayerSuggestionContext(actor) {
            @Override public net.minecraft.server.permissions.PermissionSet permissions() {
                return server.createCommandSourceStack().permissions();
            }
        };
        return server.getCommands().suggestionBox().parse(input, context).computeSuggestions().join();
    }

    static CommandBuildContext validationContext(GameTestHelper test) {
        return Commands.createValidationContext();
    }
}
