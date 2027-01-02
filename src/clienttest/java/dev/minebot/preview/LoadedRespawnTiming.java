package dev.minebot.preview;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.Vec3;

/** Optional AnchorProbe mode. One owner, one binding, one outstanding death at a time. */
final class LoadedRespawnTiming {
    private final long[] elapsed = new long[20];
    private final ItemStack cargo = new ItemStack(Items.DIAMOND, 7);
    private ServerPlayer owner, victim;
    private Object id;
    private ChunkPos chunk;
    private BlockPos head;
    private int xpLevel, completed, deathTick, readyTick, removedTick, joinedTick;
    private float progress;
    private long start;

    String tick(MinecraftServer server, ServerPlayer host, List<ServerPlayer> joins, List<ServerPlayer> deaths) {
        int tick = server.getTickCount();
        if (joins.isEmpty()) {
            check(deaths.isEmpty(), "unexpected early death");
            return null;
        }
        check(deaths.size() == completed + (victim == null ? 0 : 1)
                && joins.size() <= deaths.size() + 1, "unexpected death or duplicate login");
        var bot = joins.getLast();
        var level = server.overworld();
        check(host.level() == level && host.isAlive() && bot.level() == level
                && bot.getUUID().equals(joins.getFirst().getUUID()), "identity or dimension changed");
        if (owner == null) {
            if (!host.onGround() || bot.tickCount < 10 || !ready(server, host, bot)) return null;
            // Keep the entire bed search and the kill site inside one already ticking chunk.
            int x = (host.blockPosition().getX() >> 4) + 1, z = host.blockPosition().getZ() >> 4;
            chunk = new ChunkPos(x, z);
            if (!level.areEntitiesActuallyLoadedAndTicking(chunk)) return null;
            head = new BlockPos((x << 4) + 8, host.blockPosition().getY() + 8, (z << 4) + 8);
            prepare(server, host, bot);
            owner = host;
            return null;
        }
        check(host == owner && host.connection.player == host && !host.hasDisconnected()
                && host.blockPosition().distSqr(head) > 25 && level.areEntitiesActuallyLoadedAndTicking(chunk)
                && host.getRespawnConfig() != null && !host.getRespawnConfig().forced()
                && host.getRespawnConfig().respawnData().dimension() == level.dimension()
                && host.getRespawnConfig().respawnData().pos().equals(head)
                && level.getBlockState(head).getValue(BlockStateProperties.BED_PART) == BedPart.HEAD
                && level.getBlockState(head.south()).getValue(BlockStateProperties.BED_PART) == BedPart.FOOT,
                "owner, bed or loading changed");
        if (victim != null) {
            check(tick - deathTick < 400, "timeout on death " + (completed + 1));
            if (removedTick < 0 && victim.isRemoved()) removedTick = tick;
            if (bot == victim) return null;
            check(removedTick >= 0 && deaths.stream().noneMatch(dead -> dead == bot), "old or overlapping replacement");
            if (joinedTick < 0) joinedTick = tick;
            if (!ready(server, host, bot)) return null;
        } else check(ready(server, host, bot), "lost control between samples");
        check(bot.isAlive() && !bot.hasDisconnected() && !bot.isRemoved() && bot.connection.player == bot
                && server.getPlayerList().getPlayers().size() == 2
                && server.getPlayerList().getPlayer(bot.getUUID()) == bot, "missing live player");
        for (var dimension : server.getAllLevels())
            check(dimension.getEntity(bot.getUUID()) == (dimension == level ? bot : null), "duplicate or missing body");
        if (victim != null || completed > 0)
            check(bot.blockPosition().getY() == head.getY() && bot.blockPosition().distSqr(head) <= 5
                    && level.getBlockState(bot.blockPosition().below()).is(Blocks.GLOWSTONE)
                    && !bot.getBoundingBox().intersects(host.getBoundingBox()), "wrong landing " + bot.blockPosition());
        verifyCargo(bot);
        if (victim != null) {
            long nanos = System.nanoTime() - start;
            elapsed[completed++] = nanos;
            readyTick = tick;
            var marks = milestones(bot, completed, nanos);
            System.out.printf(Locale.ROOT, "MBTiming sample=%d deathTick=%d removedBy=%d joinedBy=%d readyTick=%d "
                            + "ticks=%d elapsedMs=%.6f within1s=%b verifiedMs=%.6f selectedMs=%.6f placingMs=%.6f pos=%s%n",
                    completed, deathTick, removedTick, joinedTick, tick, tick - deathTick, nanos / 1e6,
                    nanos <= 1_000_000_000L, marks[0] / 1e6, marks[1] / 1e6, marks[2] / 1e6, bot.blockPosition());
            victim = null;
            return null;
        }
        if (completed == elapsed.length) {
            if (tick - readyTick < 40) return null;
            Arrays.sort(elapsed);
            long within = Arrays.stream(elapsed).filter(t -> t <= 1_000_000_000L).count();
            String result = String.format(Locale.ROOT, "timing=true loadedRespawns=%d within1s=%d "
                            + "respawnP95Ms=%.6f respawnMaxMs=%.6f stableTicks=%d", completed, within,
                    elapsed[(95 * completed - 1) / 100] / 1e6, elapsed[completed - 1] / 1e6, tick - readyTick);
            System.out.println("MBTiming summary " + result);
            check(within * 100 >= completed * 95, result);
            return result;
        }
        // Free the bed before every lethal hit. The settling ticks happen outside the measurement.
        if (completed > 0 && tick - readyTick < 4) return null;
        bot.snapTo(Vec3.atBottomCenterOf(head.east(5)), 0, 0);
        bot.setDeltaMovement(Vec3.ZERO);
        bot.setOnGround(true);
        victim = bot;
        deathTick = tick;
        removedTick = joinedTick = -1;
        var source = level.damageSources().genericKill();
        start = System.nanoTime();
        // Carpet can reset health before its queued disconnect. Require the actual death callback.
        check(bot.hurtServer(level, source, Float.MAX_VALUE) && deaths.size() == completed + 1
                && deaths.getLast() == bot && joins.size() == completed + 1, "lethal callback mismatch");
        if (bot.isRemoved()) removedTick = tick;
        return null;
    }

    private void prepare(MinecraftServer server, ServerPlayer host, ServerPlayer bot) {
        var level = server.overworld();
        for (var pos : BlockPos.betweenClosed(head.offset(-3, -1, -3), head.offset(6, -1, 4)))
            level.setBlockAndUpdate(pos, Blocks.GLOWSTONE.defaultBlockState());
        var bed = BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace("red_bed"))
                .defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
        level.setBlock(head, bed.setValue(BlockStateProperties.BED_PART, BedPart.HEAD), Block.UPDATE_KNOWN_SHAPE);
        level.setBlock(head.south(), bed.setValue(BlockStateProperties.BED_PART, BedPart.FOOT), Block.UPDATE_KNOWN_SHAPE);
        host.setRespawnPosition(new ServerPlayer.RespawnConfig(
                LevelData.RespawnData.of(level.dimension(), head, 0, 0), false), false);
        check(bot.getInventory().isEmpty() && bot.totalExperience == 0, "unexpected initial cargo");
        ProbeApi.rules(server).set(GameRules.KEEP_INVENTORY, true, server);
        bot.getInventory().setItem(3, cargo.copy());
        bot.giveExperiencePoints(42);
        xpLevel = bot.experienceLevel;
        progress = bot.experienceProgress;
        System.out.println("MBTiming bed=" + head + " body=" + bot.getUUID() + " tps=20 keepInventory=true");
    }

    // As in PerformanceProbe, resolve public MineBot methods without a compile-time mod dependency.
    private boolean ready(MinecraftServer server, ServerPlayer host, ServerPlayer bot) {
        if (!bot.connection.hasClientLoaded()) return false;
        try {
            var manager = ((Optional<?>) Class.forName("dev.minebot.MineBot").getMethod("sessions", MinecraftServer.class)
                    .invoke(null, server)).orElseThrow();
            var registry = manager.getClass().getMethod("registry").invoke(manager);
            var roster = (List<?>) registry.getClass().getMethod("roster", UUID.class).invoke(registry, host.getUUID());
            check(roster.size() == 1, "wrong registration count");
            if (id == null) id = roster.getFirst();
            check(id.equals(roster.getFirst()), "binding changed");
            if (lookup(manager, "body") != bot || lookup(manager, "owner") != host) return false;
            var task = lookup(manager, "task");
            if (task == null) return false;
            check(((List<?>) task.getClass().getMethod("plan").invoke(task)).isEmpty(), "unexpected task");
            return true;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("control check failed " + failure.getCause(), failure);
        }
    }

    private Object lookup(Object manager, String method) throws ReflectiveOperationException {
        return ((Optional<?>) manager.getClass().getMethod(method, id.getClass()).invoke(manager, id)).orElse(null);
    }

    private long[] milestones(ServerPlayer bot, int sample, long elapsed) {
        try {
            var timing = Class.forName("dev.minebot.bot.SurvivalRestore")
                    .getMethod("timing", ServerPlayer.class).invoke(null, bot);
            check(timing != null, "missing respawn diagnostics");
            var type = timing.getClass();
            long order = (long) type.getMethod("order").invoke(timing);
            long verified = (long) type.getMethod("verifiedAt").invoke(timing) - start;
            long selected = (long) type.getMethod("selectedAt").invoke(timing) - start;
            long placing = (long) type.getMethod("placingAt").invoke(timing) - start;
            check(order == sample && verified > 0 && verified <= selected && selected <= placing && placing <= elapsed,
                    "missing, stale or out-of-order respawn milestones for sample " + sample);
            return new long[] { verified, selected, placing };
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("cannot verify respawn milestones " + failure, failure);
        }
    }

    private void verifyCargo(ServerPlayer bot) {
        var bag = bot.getInventory();
        for (int i = 0; i < bag.getContainerSize(); i++)
            check(i == 3 ? ItemStack.matches(bag.getItem(i), cargo) : bag.getItem(i).isEmpty(), "cargo slot " + i);
        var area = bot.getBoundingBox().inflate(10);
        check(bot.totalExperience == 42 && bot.experienceLevel == xpLevel && bot.experienceProgress == progress
                && owner.totalExperience == 0 && owner.getInventory().countItem(Items.DIAMOND) == 0
                && bot.level().getEntitiesOfClass(ItemEntity.class, area).stream().noneMatch(i -> i.getItem().is(Items.DIAMOND))
                && bot.level().getEntitiesOfClass(ExperienceOrb.class, area).isEmpty(), "bad XP or duplicate drops");
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }
}
