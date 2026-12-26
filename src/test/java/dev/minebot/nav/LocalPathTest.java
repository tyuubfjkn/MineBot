package dev.minebot.nav;

import dev.minebot.world.Observation;
import dev.minebot.world.Observation.Cell;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LocalPathTest {
    private static final Cell STONE = new Cell(true, false, false, false, List.of(new AABB(BlockPos.ZERO)));
    private static final Cell AIR = new Cell(false, false, false, false, List.of());
    private final HashMap<BlockPos, Cell> map = new HashMap<>();

    private void floor(BlockPos feet) {
        map.put(feet.below(), STONE);
        for (int i = 0; i <= 3; i++) map.put(feet.above(i), AIR);
    }

    private List<BlockPos> path(BlockPos goal) {
        var start = Vec3.atBottomCenterOf(BlockPos.ZERO);
        return LocalPath.find(new Observation(start, Vec3.atBottomCenterOf(goal), 0, 0, map), goal);
    }

    @Test void rerouteWithoutDigging() {
        for (int i = 0; i <= 7; ++i) {
            floor(new BlockPos(i, 0, 0));
            if (i <= 4) floor(new BlockPos(i, 0, 1));
        }
        var cliff = new BlockPos(1, 0, 0);
        map.remove(cliff.below());
        map.put(cliff.east(), STONE);
        map.put(cliff.east().above(), STONE);
        map.put(cliff.east(2), new Cell(false, true, false, false, List.of()));
        map.put(cliff.east(4), STONE);
        var goal = BlockPos.ZERO.east(7);
        var route = path(goal);
        assertEquals(goal, route.getLast());
        assertEquals(BlockPos.ZERO.south(), route.getFirst());
        assertTrue(route.contains(BlockPos.ZERO.east(5).above()));
        assertFalse(route.contains(cliff.east(2)));
        map.put(cliff.east(3).above(2), STONE);
        assertFalse(path(goal).contains(goal), "Cannot jump under a low ceiling");
    }

    @Test void doorLeafMustClearBothStandingAndTravel() {
        for (int i = 0; i <= 4; ++i) floor(BlockPos.ZERO.east(i));
        var door = BlockPos.ZERO.east();
        var goal = door.east(3);
        map.put(door, new Cell(false, false, true, true, List.of(new AABB(0, 0, 0, 1, 1, 0.1875))));
        assertEquals(goal, path(goal).getLast());
        map.put(door, new Cell(false, false, true, true, List.of(new AABB(0, 0, 0, 0.1875, 1, 1))));
        assertTrue(path(goal).isEmpty(), "Open door across approach");
        map.put(door, new Cell(false, false, true, false, List.of()));
        assertTrue(path(goal).isEmpty(), "Cannot open a closed door");
    }

    @Test void beyondObservationOnlyApproachReachableSafeCells() {
        for (int i = 0; i <= 11; ++i) floor(BlockPos.ZERO.east(i));
        var far = BlockPos.ZERO.east(100);
        assertEquals(BlockPos.ZERO.east(11), path(far).getLast());
        map.remove(BlockPos.ZERO.east(4).above());
        assertEquals(BlockPos.ZERO.east(3), path(far).getLast());
    }

    @Test void takeOnlyTheStableApproachToTheBend() {
        var corner = BlockPos.ZERO.east(7);
        var goal = corner.south(7);
        for (int i = 0; i <= 7; ++i) {
            floor(BlockPos.ZERO.east(i));
            floor(corner.south(i));
        }
        assertEquals(goal, path(goal).getLast());
        map.put(BlockPos.ZERO.east().below(), new Cell(true, true, false, false, STONE.collision()));
        assertTrue(path(goal).isEmpty(), "A full collision cube can still be unsafe to walk on");
        for (int i = 0; i <= 7; ++i) floor(BlockPos.ZERO.south().east(i));
        var alternate = path(goal);
        assertEquals(BlockPos.ZERO.south(), alternate.getFirst());
        assertEquals(goal, alternate.getLast());
    }

    @Test void avoidWorkSitesAlongsideExistingObstacles() {
        var origin = BlockPos.ZERO;
        for (int x = 0; x <= 5; x++)
            for (int z = -1; z <= 1; z++) floor(new BlockPos(x, 0, z));
        var goal = origin.east(5);
        var view = new Observation(Vec3.atBottomCenterOf(origin), Vec3.atBottomCenterOf(goal), 0, 0, map);
        var path = new LocalPath.Search(view, goal, Set.of(origin.east(2).south()), goal,
                Set.of(origin.east(2))).advance(64);
        assertTrue(path.contains(origin.east(2).north()));
        assertEquals(goal, path.getLast());
    }

    @Test void preferRearApproachWhenBothSidesAreEquallyReachable() {
        for (int x = 0; x <= 4; x++)
            for (int z = 0; z <= 4; z++) floor(new BlockPos(x, 0, z));
        var goal = new BlockPos(4, 0, 4);
        var view = new Observation(Vec3.atBottomCenterOf(BlockPos.ZERO), Vec3.atBottomCenterOf(goal), 0, 0, map);
        for (var rear : List.of(goal.north(3), goal.west(3))) {
            var path = new LocalPath.Search(view, goal, Set.of(), rear).advance(64);
            assertTrue(path.contains(rear), "Should approach on the trailing side");
        }
    }
}
