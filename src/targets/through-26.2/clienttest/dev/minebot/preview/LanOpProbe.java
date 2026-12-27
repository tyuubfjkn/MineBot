package dev.minebot.preview;

import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;

/** For versions where PlayerList.isOp includes a global LAN command grant. */
final class LanOpProbe {
    private LanOpProbe() {}

    static void verify(IntegratedServer server, ServerPlayer bot) {
        var players = server.getPlayerList();
        var identity = bot.nameAndId();
        if (!players.isAllowCommandsForAllPlayers()) throw new AssertionError("Global LAN grant unavailable");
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
        if (players.isOp(identity) || bot.permissions().hasPermission(Permissions.COMMANDS_MODERATOR))
            throw new AssertionError("Companion kept global LAN commands");
    }
}
