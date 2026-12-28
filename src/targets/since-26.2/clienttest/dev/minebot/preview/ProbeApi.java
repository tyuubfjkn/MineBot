package dev.minebot.preview;

import java.lang.reflect.Method;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.gamerules.GameRules;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Only used inside an isolated test client. Never invoke the LAN networking method. */
final class ProbeApi {
    private ProbeApi() {}

    static LevelSettings settings(String name, boolean cheats) { return ProbeWorld.settings(name, cheats); }
    static GameRules rules(MinecraftServer server) { return ProbeWorld.rules(server); }
    static Screen screen(Minecraft mc) { return mc.gui.screen(); }
    static void show(Minecraft mc, Screen screen) { mc.gui.setScreen(screen); }
    static boolean hasOverlay(Minecraft mc) { return mc.gui.overlay() != null; }

    static void beforePublish(Method handler, IntegratedServer server) throws ReflectiveOperationException {
        handler.invoke(server, MinecraftServer.MultiplayerScope.LAN, 0,
                new CallbackInfoReturnable<Boolean>("publishServer", false));
    }

    static void grantGuests(IntegratedServer server, ServerPlayer bot) {
        GuestCommands.enable(server, bot);
    }
}
