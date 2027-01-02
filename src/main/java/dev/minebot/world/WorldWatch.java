package dev.minebot.world;

import dev.minebot.MineBot;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.task.Ticket;
import dev.minebot.world.Observation.Cell;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Server-thread observations for this world. Only capture results can leave the thread. */
public final class WorldWatch {
    private static final int RADIUS = 16;
    private static final int COLUMNS_PER_TICK = 24;
    private static final List<BlockPos> OFFSETS = offsets();
    private final SessionManager sessions;
    private final Map<BotId, History> histories = new HashMap<>();
    private final Map<Ticket, TargetLock> targets = new HashMap<>();

    private static List<BlockPos> offsets() {
        var offsets = new ArrayList<BlockPos>();
        for (var p : BlockPos.spiralAround(BlockPos.ZERO, RADIUS, Direction.EAST, Direction.SOUTH)) {
            if (Math.abs(p.getX()) <= 1 && Math.abs(p.getZ()) <= 1) continue;
            if (p.getX() * p.getX() + p.getZ() * p.getZ() <= RADIUS * RADIUS) offsets.add(p.immutable());
        }
        return List.copyOf(offsets);
    }

    // Only a sampled block's terrain is shared, never another actor's history or safety decision.
    private final Map<BlockPos, Cell> samples = new HashMap<>();
    private ServerLevel sampledLevel;
    private int sampledTick;

    private Cell sample(ServerLevel level, BlockPos pos) {
        int tick = level.getServer().getTickCount();
        if (sampledLevel != level || tick != sampledTick) {
            samples.clear();
            sampledLevel = level;
            sampledTick = tick;
        }
        if (!loaded(level, new AABB(pos))) return null;
        return samples.computeIfAbsent(pos, p -> {
            var state = level.getBlockState(p);
            boolean door = state.getBlock() instanceof DoorBlock;
            return new Cell(state.isFaceSturdy(level, p, Direction.UP), hazardous(state), door,
                    door && state.getValue(DoorBlock.OPEN), state.getCollisionShape(level, p).toAabbs());
        });
    }

    /** Discard a stale waypoint before committing to a step over lost ground. */
    public static boolean supported(ServerLevel level, BlockPos feet) {
        var pos = feet.below();
        return loaded(level, new AABB(pos)) && level.getBlockState(pos).isFaceSturdy(level, pos, Direction.UP);
    }

    /** A fresh standing volume, including headroom even if the traveller is currently crouching. */
    static boolean landing(ServerPlayer bot, BlockPos feet) {
        var level = bot.level();
        var box = bot.getDimensions(Pose.STANDING).makeBoundingBox(Vec3.atBottomCenterOf(feet));
        if (!loaded(level, box.expandTowards(0, -1, 0).expandTowards(0, 4, 0))) return false;
        var floor = feet.below();
        var state = level.getBlockState(floor);
        if (hazardous(state) || !state.isCollisionShapeFullBlock(level, floor)
                || !state.isFaceSturdy(level, floor, Direction.UP)) return false;
        // Sand can still be a solid cube while its first gravity tick is pending.
        for (int depth = 1; state.getBlock() instanceof FallingBlock; depth++) {
            if (depth > 8 || !level.isInWorldBounds(floor.below(depth))) return false;
            state = level.getBlockState(floor.below(depth));
            if (FallingBlock.isFree(state)) return false;
        }
        for (var pos : BlockPos.betweenClosed(box.deflate(1e-6)))
            if (hazardous(level.getBlockState(pos))) return false;
        // Inspect the open column before a falling block has become an entity, too.
        for (int dy = 2; dy < 2 + LocalSafety.COLUMN; dy++) {
            var above = level.getBlockState(feet.above(dy));
            if (above.getBlock() instanceof FallingBlock) return false;
            if (!FallingBlock.isFree(above)) break;
        }
        return level.noCollision(bot, box) && !LocalSafety.falling(bot, box)
                && !ActionGuard.occupied(bot, box, entity -> true);
    }

    /** Only for a first local admission. Stay within four blocks of the owner's actual feet. */
    public static Optional<BlockPos> localCamp(ServerPlayer owner) {
        var level = owner.level();
        for (var column : BlockPos.spiralAround(owner.blockPosition(), 4, Direction.EAST, Direction.SOUTH)) {
            for (int dy : List.of(0, 1, -1)) {
                var feet = column.above(dy);
                if (Vec3.atBottomCenterOf(feet).distanceToSqr(owner.position()) > 16) continue;
                var space = new AABB(feet).expandTowards(0, 1, 0);
                if (!loaded(level, space.expandTowards(0, -1, 0))
                        || !level.isEmptyBlock(feet) || !level.isEmptyBlock(feet.above())) continue;
                var floor = feet.below();
                var state = level.getBlockState(floor);
                if (hazardous(state) || !state.isFaceSturdy(level, floor, Direction.UP)
                        || !state.isCollisionShapeFullBlock(level, floor)
                        || !level.getEntities(null, space).isEmpty()) continue;
                return Optional.of(feet.immutable());
            }
        }
        return Optional.empty();
    }

    /** A straight, one-wide choke point just ahead. Include the exit so a waiter stays outside. */
    public List<BlockPos> passage(ServerLevel level, BlockPos from, BlockPos next) {
        if (from.getY() != next.getY() || from.distManhattan(next) != 1) return List.of();
        var along = Direction.getNearest(next.subtract(from), null);
        var side = along.getClockWise();
        var lane = new ArrayList<BlockPos>();
        for (int i = 1; i <= RADIUS; i++) {
            var p = from.relative(along, i);
            var left = sample(level, p.relative(side));
            var right = sample(level, p.relative(side.getOpposite()));
            if (left == null || right == null) break;
            if (!left.collision().isEmpty() && !right.collision().isEmpty()) lane.add(p);
            else if (!lane.isEmpty()) {
                lane.add(p);
                break;
            } else if (i == 2) break;
        }
        return lane;
    }

    private final class History {
        long ownerHits;
        long bodyHits;
        int cursor;
        int lastTick = -1;
        BlockPos lastCenter;
        final Map<BlockPos, Cell> terrain = new HashMap<>();
        Map<BlockPos, Cell> snapshot = Map.of();

        void refresh(ServerPlayer bot, BlockPos goal) {
            var level = bot.level();
            int tick = level.getServer().getTickCount();
            if (tick == lastTick) return;
            var feet = bot.blockPosition();
            if (tick - lastTick > 40 || goal != null && lastCenter != null && lastCenter.distSqr(feet) > 9) {
                terrain.clear();
                cursor = 0;
            } else if (!feet.equals(lastCenter)) terrain.keySet().removeIf(pos -> {
                long dx = pos.getX() - feet.getX(), dz = pos.getZ() - feet.getZ();
                return dx * dx + dz * dz > RADIUS * RADIUS || Math.abs(pos.getY() - feet.getY()) > 2;
            });
            // Offsets sampled at the previous centre do not cover the same ring here.
            // Restart near the body so a turn just behind it cannot remain unknown for a full spiral.
            if (!feet.equals(lastCenter)) cursor = 0;
            lastTick = tick;
            lastCenter = feet.immutable();
            for (var pos : BlockPos.betweenClosed(feet.offset(-1, 0, -1), feet.offset(1, 0, 1)))
                sampleColumn(level, pos);
            // Spend part of the same budget looking ahead so a long walk doesn't outrun
            // the rolling spiral and repeatedly detour toward unrelated sampled columns.
            int columns = COLUMNS_PER_TICK;
            if (goal != null) {
                var p = feet;
                for (int i = 1; i <= 10; i++) {
                    int dx = goal.getX() - p.getX(), dz = goal.getZ() - p.getZ();
                    if (dx == 0 && dz == 0) break;
                    p = Math.abs(dx) >= Math.abs(dz) ? p.offset(Integer.signum(dx), 0, 0)
                            : p.offset(0, 0, Integer.signum(dz));
                    if (i > 1) {
                        sampleColumn(level, p);
                        columns--;
                    }
                }
            }
            for (int i = 0; i < columns; i++) {
                sampleColumn(level, feet.offset(OFFSETS.get(cursor)));
                cursor = (cursor + 1) % OFFSETS.size();
            }
            snapshot = Map.copyOf(terrain);
        }

        private void sampleColumn(ServerLevel level, BlockPos center) {
            for (int dy = -2; dy <= 2; dy++) {
                var pos = center.above(dy).immutable();
                var cell = sample(level, pos);
                if (cell == null) terrain.remove(pos);
                else terrain.put(pos, cell);
            }
        }
    }

    public WorldWatch(SessionManager sessions) { this.sessions = sessions; }

    /** Sample the owner's ray once, on issuance. Ordinary navigation never scans for ore. */
    public Optional<TargetLock> lockIron(ServerPlayer owner, Ticket pending, int limit) {
        return lock(owner, pending, limit, false);
    }

    public Optional<TargetLock> lockBridge(ServerPlayer owner, Ticket pending, int length) {
        return lock(owner, pending, length, true);
    }

    private Optional<TargetLock> lock(ServerPlayer owner, Ticket pending, int limit, boolean bridge) {
        if (owner == null || pending == null || limit < 1 || limit > (bridge ? 5 : 8)
                || sessions.watch() != this
                || sessions.owner(pending.bot()).orElse(null) != owner
                || MineBot.sessions(owner.level().getServer()).orElse(null) != sessions) return Optional.empty();
        var task = sessions.task(pending.bot()).orElseThrow();
        var lock = new TargetLock(sessions, pending, owner.level());
        if (!task.trackTarget(pending, lock::close)) return Optional.empty();
        // A stop or replacement during the sample must also retire this lock.
        targets.put(pending, lock);
        if (bridge) lock.captureBridge(owner, limit);
        else lock.capture(owner, limit);
        if (lock.positions().isEmpty() || targets.get(pending) != lock) {
            lock.close();
            return Optional.empty();
        }
        return Optional.of(lock);
    }

    /** Detached, non-executable issuance samples survive a provider round trip and safe replans. */
    public TargetLock sample(ServerPlayer owner, Ticket key, boolean bridge) {
        if (key.revision() >= 0 || targets.containsKey(key) || sessions.owner(key.bot()).orElse(null) != owner)
            throw new IllegalArgumentException("Invalid observation.");
        var sample = new TargetLock(sessions, key, owner.level());
        var bot = sessions.body(key.bot()).orElseThrow();
        if (!together(bot, owner)) return sample;
        targets.put(key, sample);
        try {
            if (bridge) sample.captureBridge(owner, 5);
            else sample.capture(owner, 8);
            if (sample.positions().isEmpty()) sample.close();
            return sample;
        } catch (RuntimeException e) {
            sample.close();
            throw e;
        }
    }

    public TargetLock bind(TargetLock original, Ticket candidate, List<BlockPos> selected,
                           java.util.Set<BlockPos> mined, int placed) {
        var copy = original.bind(candidate, selected, mined, placed);
        var slot = sessions.task(candidate.bot()).orElseThrow();
        if (targets.containsKey(candidate) || !slot.trackTarget(candidate, copy::close))
            throw new IllegalArgumentException("Expired observation.");
        targets.put(candidate, copy);
        return copy;
    }

    /** Resolve an existing sample only. A later reply can never take a new ray. */
    public Optional<TargetLock> pendingTarget(Ticket ticket, boolean bridge, int count) {
        var slot = sessions.task(ticket.bot()).orElse(null);
        if (slot == null || !ticket.equals(slot.pending().orElse(null))) return Optional.empty();
        return Optional.ofNullable(targets.get(ticket)).filter(lock -> lock.matches(ticket, bridge, count));
    }

    TargetLock.Obstruction obstruction(Ticket pending, ServerPlayer bot, ServerPlayer owner) {
        var target = targets.get(pending);
        return target == null ? null : target.obstruction(bot, owner);
    }

    public void changed(ServerLevel level, BlockPos pos) {
        if (sampledLevel == level && !samples.isEmpty()) samples.clear();
        if (targets.isEmpty()) return;
        for (var lock : targets.values()) lock.changed(level, pos);
    }

    /** A null chunk denotes the whole level. Do not revive entries on reload. */
    public void unload(ServerLevel level, ChunkPos chunk) {
        if (sampledLevel == level) samples.clear();
        for (var lock : List.copyOf(targets.values())) lock.unload(level, chunk);
    }

    void release(Ticket ticket, TargetLock lock) { targets.remove(ticket, lock); }

    public Observation capture(ServerPlayer owner, BotId id) {
        return capture(owner, id, null);
    }

    public Observation capture(ServerPlayer owner, BotId id, BlockPos goal) {
        if (sessions.owner(id).orElseThrow() != owner) throw new IllegalArgumentException("Wrong owner");
        var body = sessions.body(id).orElseThrow();
        if (!together(body, owner)) throw new IllegalStateException("Companion unavailable");
        var history = histories.computeIfAbsent(id, ignored -> new History());
        history.refresh(body, goal);
        return new Observation(body.position(), owner.position(), history.bodyHits, history.ownerHits, history.snapshot);
    }

    void damage(BotId id, boolean ownerHit) {
        var history = histories.computeIfAbsent(id, ignored -> new History());
        if (ownerHit) history.ownerHits++;
        else history.bodyHits++;
    }

    public void forget(BotId id) {
        sessions.guard().forget(id);
        histories.remove(id);
    }

    static boolean together(ServerPlayer body, ServerPlayer owner) {
        return body.isAlive() && owner.isAlive() && body.level() == owner.level();
    }

    /** Include the collision query's neighbouring blocks. Never ask the loader to supply a chunk. */
    public static boolean loaded(ServerLevel level, AABB box) {
        if (!level.isInWorldBounds(BlockPos.containing(box.minX, box.minY, box.minZ))
                || !level.isInWorldBounds(BlockPos.containing(box.maxX, box.maxY, box.maxZ))
                || !level.getWorldBorder().isWithinBounds(box)) return false;
        for (int x = ((int) Math.floor(box.minX) - 1) >> 4; x <= ((int) Math.floor(box.maxX) + 1) >> 4; x++) {
            for (int z = ((int) Math.floor(box.minZ) - 1) >> 4; z <= ((int) Math.floor(box.maxZ) + 1) >> 4; z++) {
                if (level.getChunkSource().getChunkNow(x, z) == null) return false;
            }
        }
        return true;
    }

    public static boolean hazardous(BlockState state) {
        // The walking controller brakes on normal ground. A higher surface friction factor in
        // vanilla retains more velocity. Reject it in both snapshots and live support checks.
        return state.getBlock().getFriction() > 0.6F
                || !state.getFluidState().isEmpty() || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.CACTUS) || state.is(Blocks.SWEET_BERRY_BUSH)
                || state.is(Blocks.WITHER_ROSE) || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.COBWEB)
                || state.is(Blocks.CAMPFIRE) || state.is(Blocks.SOUL_CAMPFIRE) || state.is(Blocks.POINTED_DRIPSTONE)
                || state.is(Blocks.NETHER_PORTAL) || state.is(Blocks.END_PORTAL) || state.is(Blocks.LAVA_CAULDRON);
    }
}
