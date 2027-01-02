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

    static String playerDataDirectory() { return LevelResource.PLAYER_DATA_DIR.getId(); }

    static LevelSettings settings(String name, boolean cheats) {
        return settings(name, cheats, false);
    }

    static LevelSettings settings(String name, boolean cheats, boolean hardcore) {
        var data = WorldDataConfiguration.DEFAULT;
        return new LevelSettings(name, GameType.SURVIVAL, hardcore, hardcore ? Difficulty.HARD : Difficulty.NORMAL, cheats,
                new GameRules(data.enabledFeatures()), data);
    }

    static GameRules rules(MinecraftServer server) { return server.overworld().getGameRules(); }
}
