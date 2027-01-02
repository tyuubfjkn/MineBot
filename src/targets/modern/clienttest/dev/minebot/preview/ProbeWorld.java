package dev.minebot.preview;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelResource;

final class ProbeWorld {
    private ProbeWorld() {}

    static String playerDataDirectory() { return LevelResource.PLAYER_DATA_DIR.id(); }

    static LevelSettings settings(String name, boolean cheats) {
        return settings(name, cheats, false);
    }

    static LevelSettings settings(String name, boolean cheats, boolean hardcore) {
        return new LevelSettings(name, GameType.SURVIVAL,
                new LevelSettings.DifficultySettings(hardcore ? Difficulty.HARD : Difficulty.NORMAL, hardcore, hardcore),
                cheats, WorldDataConfiguration.DEFAULT);
    }

    static GameRules rules(MinecraftServer server) { return server.getGameRules(); }
}
