package dev.minebot.team;

import dev.minebot.task.Ticket;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/** Server-thread only. Work sites last through pickup. A movement intent lasts at most one tick. */
public final class Reservations {
    private record Cell(ResourceKey<Level> dimension, BlockPos pos) {}

    private final Function<Ticket, ResourceKey<Level>> currentDimension;
    private final Map<Cell, Ticket> sites = new LinkedHashMap<>();
    private final Map<Cell, Ticket> passages = new HashMap<>();
    private final Map<Cell, Ticket> steps = new HashMap<>();

    public Reservations(Function<Ticket, ResourceKey<Level>> currentDimension) {
        this.currentDimension = Objects.requireNonNull(currentDimension);
    }

    public int size() { return sites.size(); }

    public boolean claim(Ticket ticket, BlockPos pos) { return claimAll(ticket, List.of(pos)); }

    /** All-or-nothing, including the supporting lip of a bridge. */
    public boolean claimAll(Ticket ticket, List<BlockPos> positions) {
        var cells = availableCells(ticket, currentDimension.apply(ticket), positions);
        if (cells.isEmpty()) return false;
        cells.forEach(cell -> sites.put(cell, ticket));
        return true;
    }

    /** A candidate owns nothing. Recheck on the live ticket when actually claiming the site. */
    public boolean available(ResourceKey<Level> dimension, List<BlockPos> positions) {
        return !availableCells(null, dimension, positions).isEmpty();
    }

    /** Preflight a team replacement without revoking a single old claim. */
    public boolean canReplace(ResourceKey<Level> dimension, List<BlockPos> positions, Set<Ticket> replacing) {
        if (dimension == null || positions.isEmpty()) return false;
        for (var pos : positions) {
            var holder = sites.get(new Cell(dimension, pos));
            if (holder != null && !replacing.contains(holder)) return false;
        }
        return true;
    }

    private List<Cell> availableCells(Ticket ticket, ResourceKey<Level> dimension, List<BlockPos> positions) {
        if (dimension == null || positions.isEmpty()) return List.of();
        var cells = positions.stream().map(p -> new Cell(dimension, p.immutable())).toList();
        for (var cell : cells) {
            var holder = sites.get(cell);
            if (holder != null && !holder.equals(ticket)) return List.of();
        }
        return cells;
    }

    public boolean owns(Ticket ticket, BlockPos pos) {
        var dimension = currentDimension.apply(ticket);
        return dimension != null && ticket.equals(sites.get(new Cell(dimension, pos)));
    }

    public void release(Ticket ticket) {
        sites.values().removeIf(ticket::equals);
        leavePassage(ticket);
        steps.values().removeIf(ticket::equals);
    }

    /** Nearby slices of one vein take turns so their drops cannot merge in flight. */
    public boolean turn(Ticket ticket) {
        for (var holder : sites.values()) {
            if (holder.requestId().equals(ticket.requestId())) return holder.equals(ticket);
        }
        return false;
    }

    public void leavePassage(Ticket ticket) {
        passages.values().removeIf(ticket::equals);
    }

    /** Reserve only a short, observed one-wide stretch. A follower cannot queue inside either exit. */
    public boolean enter(Ticket ticket, List<BlockPos> lane) {
        var dimension = currentDimension.apply(ticket);
        if (dimension == null) return false;
        for (var pos : lane) {
            var holder = passages.get(new Cell(dimension, pos));
            if (holder != null && !holder.equals(ticket)) return false;
        }
        leavePassage(ticket);
        for (var pos : lane) passages.put(new Cell(dimension, pos.immutable()), ticket);
        return true;
    }

    public void beginTick() { steps.clear(); }

    public boolean step(Ticket ticket, BlockPos feet) {
        var dimension = currentDimension.apply(ticket);
        if (dimension == null || obstructed(ticket, feet)) return false;
        var holder = steps.putIfAbsent(new Cell(dimension, feet.immutable()), ticket);
        return holder == null || holder.equals(ticket);
    }

    /** Keep followers clear of the pickup area. Assigned miners can approach adjacent cells. */
    public Set<BlockPos> occupied(Ticket ticket) {
        if (sites.isEmpty()) return Set.of();
        var blocked = new HashSet<BlockPos>();
        int margin = sites.containsValue(ticket) ? 0 : 1;
        var dimension = currentDimension.apply(ticket);
        sites.forEach((cell, holder) -> {
            if (cell.dimension != dimension || holder.equals(ticket)) return;
            var p = cell.pos;
            for (var feet : BlockPos.betweenClosed(p.offset(-margin, -2, -margin), p.offset(margin, 1, margin)))
                blocked.add(feet.immutable());
        });
        return Set.copyOf(blocked);
    }

    public boolean obstructed(Ticket ticket, BlockPos feet) {
        if (sites.isEmpty()) return false;
        var dimension = currentDimension.apply(ticket);
        int margin = sites.containsValue(ticket) ? 0 : 1;
        for (var entry : sites.entrySet()) {
            var cell = entry.getKey();
            if (cell.dimension != dimension || entry.getValue().equals(ticket)) continue;
            var delta = feet.subtract(cell.pos);
            if (Math.abs(delta.getX()) <= margin && Math.abs(delta.getZ()) <= margin
                    && delta.getY() >= -2 && delta.getY() <= 1) return true;
        }
        return false;
    }
}
