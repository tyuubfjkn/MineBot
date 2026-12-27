package dev.minebot.world;

import dev.minebot.carpet.CarpetBody;
import dev.minebot.compat.WorldApi;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Server thread, one online companion. No terrain cache or player list scan. */
final class LocalSafety {
    private static final int RANGE = 8;
    static final int COLUMN = 4;
    private record Incident(UUID victim, String danger) {}
    private final Map<Incident, Integer> incidents = new HashMap<>();
    private static final String HEAT = "fire or hot footing";
    private static final String FALL = "a dangerous drop";

    static boolean visible(ServerPlayer bot, ServerPlayer player) {
        return player != bot && bot.level() == player.level() && player.isAlive() && !player.isSpectator()
                && bot.distanceToSqr(player) <= RANGE * RANGE && !player.isInvisible() && !CarpetBody.fake(player)
                && WorldWatch.loaded(bot.level(), new AABB(bot.getEyePosition(), player.getEyePosition()))
                && bot.hasLineOfSight(player);
    }

    static List<ServerPlayer> nearby(ServerPlayer bot) {
        return bot.level().getEntitiesOfClass(ServerPlayer.class, bot.getBoundingBox().inflate(RANGE),
                player -> visible(bot, player));
    }

    static boolean hot(ServerPlayer player, AABB box) {
        var level = player.level();
        var contact = box.deflate(1e-5).expandTowards(0, -0.02, 0);
        if (!WorldWatch.loaded(level, contact)) return false;
        for (var pos : BlockPos.betweenClosed(contact)) {
            var state = level.getBlockState(pos);
            if (state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
                    || state.getFluidState().is(FluidTags.LAVA) || CampfireBlock.isLitCampfire(state)) return true;
        }
        return false;
    }

    static boolean falling(ServerPlayer player, AABB box) {
        var level = player.level();
        var overhead = box.expandTowards(0, 4, 0);
        if (!WorldWatch.loaded(level, overhead)) return false;
        for (var block : level.getEntitiesOfClass(FallingBlockEntity.class, overhead)) {
            if (block.getY() < box.minY || block.getDeltaMovement().y > 0) continue;
            if (level.noBlockCollision(player, box.expandTowards(0, Math.max(0, block.getY() - box.maxY), 0)))
                return true;
        }
        return false;
    }

    /** Include reported client motion and server impulses, limited to the next half block. */
    static Vec3 motion(ServerPlayer player) {
        var delta = player.getKnownMovement();
        if (player.getDeltaMovement().horizontalDistanceSqr() > delta.horizontalDistanceSqr())
            delta = player.getDeltaMovement();
        var horizontal = new Vec3(delta.x, 0, delta.z);
        return horizontal.horizontalDistanceSqr() > 0.25 ? horizontal.normalize().scale(0.5) : horizontal;
    }

    /** Include the two blocks of required headroom over a new walkway. */
    static AABB workArea(BlockPos pos, boolean placing) {
        var cell = new AABB(pos);
        return placing ? cell.expandTowards(0, -COLUMN, 0).expandTowards(0, 2, 0)
                : cell.expandTowards(0, COLUMN, 0);
    }

    /** Nearby open columns can be landing sites or upward exits. A full floor separates the work. */
    static boolean exposed(ServerPlayer player, BlockPos pos, boolean placing) {
        var box = player.getBoundingBox().expandTowards(motion(player));
        if (!workArea(pos, placing).intersects(box)) return false;
        if (new AABB(pos).intersects(box) || placing && box.minY >= pos.getY() + 1) return true;
        return openColumn(player, pos, box, placing ? -1 : 1, COLUMN);
    }

    static boolean hanging(ServerPlayer bot, BlockPos support) {
        var below = bot.level().getBlockState(support.below());
        return WorldApi.isSpeleothem(below.getBlock())
                && below.getValue(BlockStateProperties.VERTICAL_DIRECTION) == Direction.DOWN;
    }

    static boolean belowSpike(ServerPlayer player, BlockPos pos, AABB box) {
        int depth = pos.getY() - player.blockPosition().getY();
        return depth > 0 && new AABB(pos).expandTowards(0, -depth, 0).intersects(box)
                && openColumn(player, pos, box, -1, depth);
    }

    /** After the swept box intersects, diagonal motion must overlap X and Z at the same time. */
    static boolean diagonalOverlap(AABB body, Vec3 motion, AABB column) {
        if (motion.x == 0 || motion.z == 0) return true;
        double x1 = (column.minX - body.maxX) / motion.x;
        double x2 = (column.maxX - body.minX) / motion.x;
        double z1 = (column.minZ - body.maxZ) / motion.z;
        double z2 = (column.maxZ - body.minZ) / motion.z;
        double enter = Math.max(Math.min(x1, x2), Math.min(z1, z2));
        double leave = Math.min(Math.max(x1, x2), Math.max(z1, z2));
        return Math.max(0, enter) < Math.min(1, leave);
    }

    private static boolean openColumn(ServerPlayer player, BlockPos pos, AABB box, int direction, int limit) {
        var level = player.level();
        for (int offset = 1; offset <= limit; offset++) {
            var between = pos.above(direction * offset);
            var slice = new AABB(between);
            if (slice.intersects(box)) return true;
            if (!WorldWatch.loaded(level, slice)) return true;
            if (level.getBlockState(between).isCollisionShapeFullBlock(level, between)) return false;
        }
        return false;
    }

    private static boolean drop(ServerPlayer player, Vec3 feet) {
        var level = player.level();
        var air = new AABB(feet, feet.add(0, -3.99, 0)).inflate(0.01, 0, 0);
        if (!WorldWatch.loaded(level, air)) return false;
        for (var pos : BlockPos.betweenClosed(air.deflate(1e-5)))
            if (!level.getBlockState(pos).isAir()) return false;
        return true;
    }

    static String danger(ServerPlayer player) {
        var box = player.getBoundingBox();
        if (hot(player, box) || player.isOnFire()) return HEAT;
        if (falling(player, box)) return "a falling block";
        if (player.getAbilities().flying || player.isPassenger() || player.isFallFlying()
                || player.isInWater() || player.onClimbable()) return null;
        if (!player.onGround() && (player.fallDistance > 3
                || player.getDeltaMovement().y < -0.1 && drop(player, player.position()))) return FALL;
        var delta = motion(player);
        if (player.onGround() && delta.horizontalDistanceSqr() > 0.0004) {
            var next = box.expandTowards(delta);
            if (WorldWatch.loaded(player.level(), next) && player.level().noBlockCollision(player, next)) {
                if (hot(player, next)) return HEAT;
                if (!player.isCrouching() && drop(player, player.position().add(delta))) return FALL;
            }
        }
        return null;
    }

    /** Coalesce generic damage separately. A physical hazard stays active while observed. */
    void warn(String name, ServerPlayer bot, ServerPlayer owner, ServerPlayer victim, String danger, boolean hit,
              String ownerProgress) {
        var incident = new Incident(victim.getUUID(), danger);
        int tick = bot.tickCount;
        int deadline = incidents.getOrDefault(incident, Integer.MIN_VALUE);
        incidents.put(incident, Math.max(deadline, tick + (hit ? 10 : 1)));
        if (deadline >= tick) return;
        if (victim != bot) victim.sendSystemMessage(Component.literal(name + " warning! Watch out for " + danger + "."
                + (victim == owner ? ownerProgress : "")));
        if (victim != owner) owner.sendSystemMessage(Component.literal(name + " warning! "
                + (victim == bot ? "I'm in danger" : "A nearby player is in danger") + " (" + danger + ")." + ownerProgress));
    }

    ActionGuard.Alert alert(ServerPlayer bot) {
        incidents.values().removeIf(end -> end < bot.tickCount);
        if (incidents.isEmpty()) return ActionGuard.Alert.NONE;
        for (var incident : incidents.keySet())
            if (!incident.victim().equals(bot.getUUID())) return ActionGuard.Alert.PLAYER_DANGER;
        return ActionGuard.Alert.SELF_DANGER;
    }
}
