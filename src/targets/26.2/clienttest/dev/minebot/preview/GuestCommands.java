package dev.minebot.preview;

import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.level.ServerPlayer;

final class GuestCommands {
    private GuestCommands() {}

    static void enable(IntegratedServer server, ServerPlayer bot) {
        server.setCommandsAllowedForOtherPlayers(true);
        LanOpProbe.verify(server, bot);
    }
}
