package dev.minebot.carpet;

import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class RespawnChunksTest {
    @Test void fractionalLogoutNeedsTheSameCollisionNeighborsAsTheLiveCheck() {
        var box = new AABB(14.6, 64, -15.2, 15.2, 65.8, -14.6);
        assertEquals(new CarpetBody.Chunks(0, 1, -2, -1), CarpetBody.Chunks.collision(box));
    }

    @Test void interiorLogoutRequestsNoUnnecessaryNeighbors() {
        var box = new AABB(2.2, 64, 10.1, 2.8, 65.8, 10.7);
        assertEquals(new CarpetBody.Chunks(0, 0, 0, 0), CarpetBody.Chunks.collision(box));
    }
}
