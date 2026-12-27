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
        var data = WorldDataConfiguration.DEFAULT;
        return new LevelSettings(name, GameType.SURVIVAL, false, Difficulty.NORMAL, cheats,
                new GameRules(data.enabledFeatures()), data);
    }

    static GameRules rules(MinecraftServer server) { return server.overworld().getGameRules(); }
}
