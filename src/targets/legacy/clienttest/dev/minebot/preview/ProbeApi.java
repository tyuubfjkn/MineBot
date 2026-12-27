package dev.minebot.preview;

import java.lang.reflect.Method;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.gamerules.GameRules;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Only used inside an isolated test client. Never invoke the LAN networking method. */
final class ProbeApi {
    private ProbeApi() {}

    static LevelSettings settings(String name, boolean cheats) {
        var data = WorldDataConfiguration.DEFAULT;
        return new LevelSettings(name, GameType.SURVIVAL, false, Difficulty.NORMAL, cheats,
                new GameRules(data.enabledFeatures()), data);
    }

    static Screen screen(Minecraft mc) { return mc.screen; }
    static boolean hasOverlay(Minecraft mc) { return mc.getOverlay() != null; }
    static boolean visible(Button button) { return button.visible; }
    static GameRules rules(MinecraftServer server) { return server.overworld().getGameRules(); }

    static void beforePublish(Method handler, IntegratedServer server) throws ReflectiveOperationException {
        handler.invoke(server, GameType.SURVIVAL, true, 0,
                new CallbackInfoReturnable<Boolean>("publishServer", false));
    }

    static void grantGuests(IntegratedServer server, ServerPlayer bot) {
        var players = server.getPlayerList();
        var identity = bot.nameAndId();
        players.setAllowCommandsForAllPlayers(true);
        if (players.isOp(identity) || bot.permissions().hasPermission(Permissions.COMMANDS_MODERATOR))
            throw new AssertionError("Global LAN grant reached a companion");
        // An explicit OP entry must remain detectable but cannot grant effective privileges,
        // even during the command-tree update in the same tick.
        try {
            players.op(identity);
            if (!players.isOp(identity) || bot.permissions().hasPermission(Permissions.COMMANDS_MODERATOR))
                throw new AssertionError("Companion OP entry hidden or effective permission leaked");
        } finally {
            players.deop(identity);
        }
        if (players.isOp(identity)) throw new AssertionError("Companion kept global LAN commands");
    }
}
