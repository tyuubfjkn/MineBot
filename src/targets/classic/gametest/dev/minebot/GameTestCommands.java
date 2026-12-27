package dev.minebot;

import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.Commands;
import net.minecraft.gametest.framework.GameTestHelper;

final class GameTestCommands {
    private GameTestCommands() {}

    static CommandBuildContext validationContext(GameTestHelper test) {
        return Commands.createValidationContext(test.getLevel().registryAccess());
    }
}
