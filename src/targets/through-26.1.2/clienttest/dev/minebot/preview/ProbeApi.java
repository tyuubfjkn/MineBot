package dev.minebot.preview;

import java.lang.reflect.Method;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.skeleton.Skeleton;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.gamerules.GameRules;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Only used inside an isolated test client. Never invoke the LAN networking method. */
final class ProbeApi {
    private ProbeApi() {}

    static String tabName(Minecraft mc, net.minecraft.client.multiplayer.PlayerInfo info) {
        return mc.gui.getTabList().getNameForDisplay(info).getString();
    }

    static boolean nativeTag(net.minecraft.client.player.AbstractClientPlayer player, boolean managed) {
        var team = player.getTeam();
        if (!managed) return team == null;
        return team != null && team.getPlayers().contains(player.getGameProfile().name())
                && team.getNameTagVisibility() == net.minecraft.world.scores.Team.Visibility.NEVER
                && team.getCollisionRule() == net.minecraft.world.scores.Team.CollisionRule.ALWAYS;
    }

    static Skeleton skeleton(ServerLevel level) { return EntityType.SKELETON.create(level, EntitySpawnReason.EVENT); }
    static Arrow arrow(ServerLevel level) { return EntityType.ARROW.create(level, EntitySpawnReason.EVENT); }
    static LevelSettings settings(String name, boolean cheats) { return ProbeWorld.settings(name, cheats); }
    static GameRules rules(MinecraftServer server) { return ProbeWorld.rules(server); }
    static Screen screen(Minecraft mc) { return mc.screen; }
    static void show(Minecraft mc, Screen screen) { mc.setScreen(screen); }
    static boolean hasOverlay(Minecraft mc) { return mc.getOverlay() != null; }

    static void beforePublish(Method handler, IntegratedServer server) throws ReflectiveOperationException {
        handler.invoke(server, GameType.SURVIVAL, true, 0,
                new CallbackInfoReturnable<Boolean>("publishServer", false));
    }

    static void grantGuests(IntegratedServer server, ServerPlayer bot) {
        server.getPlayerList().setAllowCommandsForAllPlayers(true);
        LanOpProbe.verify(server, bot);
    }
}
