package dev.minebot.world;

import dev.minebot.MineBot;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.task.TaskSlot;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;

/** Server-thread area and native protection veto. Recheck alongside ActionGuard at each actual effect. */
public final class WorkZone {
    private final SessionManager sessions;
    private final WorkPolicy policy;
    private final LocalWorkArea<ServerPlayer> area;

    public WorkZone(SessionManager sessions, WorkPolicy policy) {
        this(sessions, policy, id -> sessions.task(id).ifPresent(TaskSlot::revokeWork));
    }

    public WorkZone(SessionManager sessions, WorkPolicy policy, Consumer<BotId> cancel) {
        this.sessions = sessions;
        this.policy = policy;
        area = new LocalWorkArea<>(System::nanoTime, cancel, this::members);
    }

    private boolean localOwner(ServerPlayer owner) {
        return MineBot.localOwner(owner) && MineBot.sessions(owner.level().getServer()).orElse(null) == sessions;
    }

    private void requireOwner(ServerPlayer owner) {
        if (!localOwner(owner)) throw new IllegalArgumentException("Local owner required.");
    }

    private Map<BotId, String> members(ServerPlayer owner) {
        if (!localOwner(owner)) return Map.of();
        var registry = sessions.registry();
        var members = new LinkedHashMap<BotId, String>();
        try {
            for (var id : registry.resolve(owner.getUUID(), "all"))
                if (!registry.frozen(owner.getUUID(), id))
                    members.put(id, registry.displayName(owner.getUUID(), id));
        } catch (IllegalArgumentException unavailable) {
            return Map.of();
        }
        return members;
    }

    public String preview(ServerPlayer owner) {
        requireOwner(owner);
        var dimension = owner.level().dimension().identifier().toString();
        return area.preview(owner, owner.getUUID(), dimension, owner.blockPosition().below());
    }

    public void confirm(ServerPlayer owner) {
        requireOwner(owner);
        area.confirm(owner, owner.getUUID(), owner.level().dimension().identifier().toString());
    }

    public void revoke() { area.revoke(); }

    public void remove(BotId id) { area.remove(id); }

    public String dedicatedStatus(ServerPlayer owner) {
        var registry = sessions.registry();
        if (registry.roster(owner.getUUID()).isEmpty()) throw new IllegalArgumentException("No registered companions.");
        var pos = owner.blockPosition().below();
        var dimension = owner.level().dimension().identifier().toString();
        return dimension + " · " + (policy.contains(dimension, pos.getX(), pos.getY(), pos.getZ())
                ? "In a server work area. Individual actions still require protection checks."
                : "No work area at your current position.");
    }

    public void tick() { area.tick(this::localOwner); }

    public String status(ServerPlayer owner) {
        requireOwner(owner);
        tick();
        return area.status();
    }

    public boolean permits(BotId bot, BlockPos pos) {
        if (bot == null || pos == null) return false;
        var body = sessions.body(bot).orElse(null);
        var owner = sessions.owner(bot).orElse(null);
        if (body == null || owner == null || !WorldWatch.together(body, owner)) return false;
        var level = body.level();
        var server = level.getServer();
        var dimension = level.dimension().identifier().toString();
        boolean local = !server.isDedicatedServer() && server.getSingleplayerProfile() != null;
        if (local) {
            if (!localOwner(owner)) return false;
        } else if (!policy.contains(dimension, pos.getX(), pos.getY(), pos.getZ())) return false;
        return WorldWatch.loaded(level, new AABB(pos)) && allowed(owner, pos, local) && allowed(body, pos, false)
                && (body.mayBuild() || body.gameMode() == GameType.ADVENTURE)
                && !level.getBlockState(pos).hasBlockEntity()
                && (!local || area.permits(owner, owner.getUUID(), dimension, bot, pos));
    }

    private static boolean allowed(ServerPlayer player, BlockPos pos, boolean verifiedLocalOwner) {
        var level = player.level();
        // The owner delegates. The acting body's own item/ability checks still run at the effect.
        return (verifiedLocalOwner || !level.getServer().getPlayerList().isOp(player.nameAndId()))
                && player.mayInteract(level, pos);
    }
}
