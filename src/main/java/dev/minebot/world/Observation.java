package dev.minebot.world;

import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Worker-safe values only. Missing cells are unknown. Collision boxes use block-local coordinates. */
public record Observation(Vec3 body, Vec3 owner, long bodyHits, long ownerHits, Map<BlockPos, Cell> terrain) {
    public Observation {
        terrain = Map.copyOf(terrain);
    }

    public record Cell(boolean support, boolean hazard, boolean door, boolean open, List<AABB> collision) {
        public Cell { collision = List.copyOf(collision); }
    }
}
