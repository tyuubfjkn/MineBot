package dev.minebot.world;

import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.world.Observation.Cell;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/** Server-thread observations for this world. Only capture results can leave the thread. */
public final class WorldWatch {
    private static final int RADIUS = 16;
    private static final int COLUMNS_PER_TICK = 24;
    private static final List<BlockPos> OFFSETS = offsets();
    private final SessionManager sessions;
    private final Map<BotId, History> histories = new HashMap<>();

    private static List<BlockPos> offsets() {
        var offsets = new ArrayList<BlockPos>();
        for (var p : BlockPos.spiralAround(BlockPos.ZERO, RADIUS, Direction.EAST, Direction.SOUTH)) {
            if (Math.abs(p.getX()) <= 1 && Math.abs(p.getZ()) <= 1) continue;
            if (p.getX() * p.getX() + p.getZ() * p.getZ() <= RADIUS * RADIUS) offsets.add(p.immutable());
        }
        return List.copyOf(offsets);
    }

    private static final class History {
        long ownerHits;
        long bodyHits;
        int cursor;
        int lastTick = -1;
        BlockPos lastCenter;
        final Map<BlockPos, Cell> terrain = new HashMap<>();
        Map<BlockPos, Cell> snapshot = Map.of();

        void refresh(ServerPlayer bot) {
            var level = bot.level();
            int tick = level.getServer().getTickCount();
            if (tick == lastTick) return;
            var feet = bot.blockPosition();
            if (tick - lastTick > 40) {
                terrain.clear();
                cursor = 0;
            } else if (!feet.equals(lastCenter)) terrain.keySet().removeIf(pos -> {
                long dx = pos.getX() - feet.getX(), dz = pos.getZ() - feet.getZ();
                return dx * dx + dz * dz > RADIUS * RADIUS || Math.abs(pos.getY() - feet.getY()) > 2;
            });
            lastTick = tick;
            lastCenter = feet.immutable();
            for (var pos : BlockPos.betweenClosed(feet.offset(-1, 0, -1), feet.offset(1, 0, 1)))
                sampleColumn(level, pos);
            for (int i = 0; i < COLUMNS_PER_TICK; i++) {
                sampleColumn(level, feet.offset(OFFSETS.get(cursor)));
                cursor = (cursor + 1) % OFFSETS.size();
            }
            snapshot = Map.copyOf(terrain);
        }

        private void sampleColumn(ServerLevel level, BlockPos center) {
            for (int dy = -2; dy <= 2; dy++) {
                var pos = center.above(dy).immutable();
                if (!loaded(level, new AABB(pos))) {
                    terrain.remove(pos);
                    continue;
                }
                var state = level.getBlockState(pos);
                boolean door = state.getBlock() instanceof DoorBlock;
                terrain.put(pos, new Cell(state.isFaceSturdy(level, pos, Direction.UP), hazardous(state), door,
                        door && state.getValue(DoorBlock.OPEN), state.getCollisionShape(level, pos).toAabbs()));
            }
        }
    }

    public WorldWatch(SessionManager sessions) { this.sessions = sessions; }

    public Observation capture(ServerPlayer owner, BotId id) {
        if (sessions.owner(id).orElseThrow() != owner) throw new IllegalArgumentException("Wrong owner");
        var body = sessions.body(id).orElseThrow();
        if (!together(body, owner)) throw new IllegalStateException("Companion unavailable");
        var history = histories.computeIfAbsent(id, ignored -> new History());
        history.refresh(body);
        return new Observation(body.position(), owner.position(), history.bodyHits, history.ownerHits, history.snapshot);
    }

    public void damage(BotId id, boolean ownerHit) {
        var slot = sessions.task(id).orElseThrow();
        var history = histories.computeIfAbsent(id, ignored -> new History());
        if (ownerHit) history.ownerHits++;
        else history.bodyHits++;
        if (!slot.plan().isEmpty() || slot.pending().isPresent())
            sessions.guard().interrupt(id, ownerHit ? "you took damage" : "I took damage");
    }

    public void forget(BotId id) {
        sessions.guard().clear(id);
        histories.remove(id);
    }

    static boolean together(ServerPlayer body, ServerPlayer owner) {
        return body.isAlive() && owner.isAlive() && body.level() == owner.level()
                && body.level().dimension() == Level.OVERWORLD;
    }

    /** Include the collision query's neighbouring blocks. Never ask the loader to supply a chunk. */
    static boolean loaded(ServerLevel level, AABB box) {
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

    static boolean hazardous(BlockState state) {
        return !state.getFluidState().isEmpty() || state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.CACTUS) || state.is(Blocks.SWEET_BERRY_BUSH)
                || state.is(Blocks.WITHER_ROSE) || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.COBWEB)
                || state.is(Blocks.CAMPFIRE) || state.is(Blocks.SOUL_CAMPFIRE) || state.is(Blocks.POINTED_DRIPSTONE)
                || state.is(Blocks.NETHER_PORTAL) || state.is(Blocks.END_PORTAL) || state.is(Blocks.LAVA_CAULDRON);
    }
}
