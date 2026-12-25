package dev.minebot.world;

import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Worker-safe navigation hints. Missing cells are unknown. Cached cells can be stale after edits
 * or chunk unload until resampled. Check the live step with ActionGuard and resolve targets anew
 * on the server thread. Collision boxes use block-local coordinates.
 */
public record Observation(Vec3 body, Vec3 owner, long bodyHits, long ownerHits, Map<BlockPos, Cell> terrain) {
    public Observation {
        terrain = Map.copyOf(terrain);
    }

    public record Cell(boolean support, boolean hazard, boolean door, boolean open, List<AABB> collision) {
        public Cell { collision = List.copyOf(collision); }
    }
}
