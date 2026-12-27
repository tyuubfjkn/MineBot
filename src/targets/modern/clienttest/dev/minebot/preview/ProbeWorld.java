package dev.minebot.preview;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.gamerules.GameRules;

final class ProbeWorld {
    private ProbeWorld() {}

    static LevelSettings settings(String name, boolean cheats) {
        return new LevelSettings(name, GameType.SURVIVAL,
                new LevelSettings.DifficultySettings(Difficulty.NORMAL, false, false),
                cheats, WorldDataConfiguration.DEFAULT);
    }

    static GameRules rules(MinecraftServer server) { return server.getGameRules(); }
}
