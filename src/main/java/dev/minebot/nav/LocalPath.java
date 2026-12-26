package dev.minebot.nav;

import dev.minebot.world.Observation;
import dev.minebot.world.Observation.Cell;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;

/** Bounded A* over an immutable sample. Routes omit the starting cell and may be partial. */
public final class LocalPath {
    private LocalPath() {}

    public static List<BlockPos> find(Observation view, BlockPos goal) {
        return new Search(view, goal, Set.of(), goal).advance(2048);
    }

    private record Node(BlockPos feet, int cost, int distance, Node previous) {
        int estimate() { return cost + distance; }
    }

    static final class Search {
        private final Map<BlockPos, Cell> terrain;
        private final Set<BlockPos> blocked;
        final BlockPos goal;
        private final PriorityQueue<Node> open;
        private final Map<BlockPos, Integer> costs = new HashMap<>();
        private Node best;
        private int remaining = 2048;

        Search(Observation view, BlockPos goal, Set<BlockPos> blocked, BlockPos approach) {
            this(view, goal, blocked, approach, Set.of());
        }

        Search(Observation view, BlockPos goal, Set<BlockPos> blocked, BlockPos approach, Set<BlockPos> occupied) {
            open = new PriorityQueue<>(Comparator.comparingInt(Node::estimate).thenComparingInt(Node::distance)
                    .thenComparingDouble(node -> node.feet.distSqr(approach)));
            this.goal = goal.immutable();
            this.terrain = view.terrain();
            var avoid = new HashSet<>(blocked);
            avoid.addAll(occupied);
            this.blocked = Set.copyOf(avoid);
            var start = BlockPos.containing(view.body());
            best = new Node(start, 0, start.distManhattan(goal), null);
            if (stand(start)) {
                open.add(best);
                costs.put(start, 0);
            }
        }

        /** Null means the same search can be continued next tick. */
        List<BlockPos> advance(int budget) {
            while (!open.isEmpty() && remaining > 0 && budget-- > 0) {
                remaining--;
                Node current = open.remove();
                if (current.cost != costs.get(current.feet)) continue;
                if (current.feet.distSqr(goal) < best.feet.distSqr(goal)) best = current;
                if (current.feet.equals(goal)) break;
                for (var side : Direction.Plane.HORIZONTAL) {
                    var next = current.feet.relative(side);
                    if (!stand(next)) {
                        if (stand(next.above())) next = next.above();
                        else if (stand(next.below())) next = next.below();
                        else continue;
                    }
                    int cost = current.cost + (next.getY() == current.feet.getY() ? 1 : 3);
                    if (blocked.contains(next) || cost >= costs.getOrDefault(next, Integer.MAX_VALUE)
                            || !clearEdge(current.feet, next)) continue;
                    costs.put(next, cost);
                    open.add(new Node(next, cost, next.distManhattan(goal), current));
                }
            }
            // For a distant target, accept useful progress without exhausting the local map.
            if (!best.feet.equals(goal) && !open.isEmpty() && remaining > 0 && best.cost < 5) return null;
            var reversed = new ArrayList<BlockPos>();
            for (var node = best; node.previous != null; node = node.previous) reversed.add(node.feet);
            return List.copyOf(reversed.reversed());
        }

        private boolean stand(BlockPos feet) {
            Cell floor = terrain.get(feet.below());
            return floor != null && floor.support() && !floor.hazard() && clear(feet, 0, 0);
        }

        private boolean clearEdge(BlockPos from, BlockPos to) {
            int dx = to.getX() - from.getX(), dz = to.getZ() - from.getZ();
            int y = Math.max(from.getY(), to.getY());
            return clear(from.atY(y), dx, dz) && clear(to.atY(y), -dx, -dz);
        }

        // Check the full axis-aligned sweep, including the thin leaf of an open door.
        private boolean clear(BlockPos feet, int dx, int dz) {
            return clear(terrain.get(feet), dx, dz, 1) && clear(terrain.get(feet.above()), dx, dz, 0.81);
        }

        private boolean clear(Cell cell, int dx, int dz, double height) {
            if (cell == null || cell.hazard() || cell.door() && !cell.open()) return false;
            for (AABB shape : cell.collision()) {
                if (shape.intersects(dx < 0 ? 0 : 0.199, 0, dz < 0 ? 0 : 0.199,
                        dx > 0 ? 1 : 0.801, height, dz > 0 ? 1 : 0.801)) return false;
            }
            return true;
        }
    }
}
