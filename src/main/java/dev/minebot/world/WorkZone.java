package dev.minebot.world;

import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;

/** Server-thread area and native protection veto. Recheck alongside ActionGuard at each actual effect. */
public final class WorkZone {
    private final SessionManager sessions;
    private final WorkPolicy policy;

    public WorkZone(SessionManager sessions, WorkPolicy policy) {
        this.sessions = sessions;
        this.policy = policy;
    }

    public boolean permits(BotId bot, BlockPos pos) {
        if (bot == null || pos == null) return false;
        var body = sessions.body(bot).orElse(null);
        var owner = sessions.owner(bot).orElse(null);
        if (body == null || owner == null || !WorldWatch.together(body, owner)) return false;
        var level = body.level();
        return policy.contains(level.dimension().identifier().toString(), pos.getX(), pos.getY(), pos.getZ())
                && WorldWatch.loaded(level, new AABB(pos)) && allowed(owner, pos) && allowed(body, pos)
                && !level.getBlockState(pos).hasBlockEntity();
    }

    private static boolean allowed(ServerPlayer player, BlockPos pos) {
        var level = player.level();
        return player.gameMode() == GameType.SURVIVAL && player.mayBuild()
                && !level.getServer().getPlayerList().isOp(player.nameAndId())
                && player.mayInteract(level, pos);
    }
}
