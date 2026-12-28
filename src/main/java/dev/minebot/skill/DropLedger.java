package dev.minebot.skill;

import dev.minebot.task.Ticket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** One mine order, never serialized. Pickup totals are cumulative per spawned entity. */
public final class DropLedger<K> {
    private record Drop<K>(K kind, int size, int collected) {}
    private record Roll<K>(K kind, int maximum, List<UUID> entities) {}
    private final List<Roll<K>> rolls = new ArrayList<>();
    private final List<UUID> spawning = new ArrayList<>();
    private final Ticket origin;
    private final Map<UUID, Drop<K>> drops = new HashMap<>();
    private final Map<K, Integer> stock = new HashMap<>();
    private boolean frozen;
    private boolean pending;

    public DropLedger(Ticket origin) { this.origin = origin; }

    boolean sameOrder(Ticket t) {
        return origin.bot().equals(t.bot()) && origin.session() == t.session()
                && origin.requestId().equals(t.requestId());
    }

    int collected(UUID run) {
        return origin.requestId().equals(run) ? drops.values().stream().mapToInt(Drop::collected).sum() : 0;
    }

    void spawn(Ticket t, UUID id, K kind, int size) {
        if (!sameOrder(t) || frozen || size <= 0) return;
        if (drops.putIfAbsent(id, new Drop<>(kind, size, 0)) == null) spawning.add(id);
    }

    void commitRoll(K kind, int maximum) {
        rolls.add(new Roll<>(kind, maximum, List.copyOf(spawning)));
        spawning.clear();
    }

    // At most eight breaks. Keep the Fortune upper bound until every stack of this roll arrived.
    Map<K, Integer> reserved() {
        var capacity = new HashMap<K, Integer>();
        for (var roll : rolls) {
            int earned = 0;
            boolean complete = !roll.entities().isEmpty();
            for (var id : roll.entities()) {
                var drop = drops.get(id);
                if (drop.kind().equals(roll.kind())) earned += drop.collected();
                complete &= drop.collected() == drop.size() && drop.kind().equals(roll.kind());
            }
            if (!complete) capacity.merge(roll.kind(), Math.max(0, roll.maximum() - earned), Integer::sum);
        }
        return capacity;
    }

    public void credit(Ticket t, UUID id, int count) {
        var drop = drops.get(id);
        if (drop == null || !sameOrder(t) || frozen || count <= drop.collected()) return;
        if (count > drop.size()) {
            freeze();
            return;
        }
        stock.merge(drop.kind(), count - drop.collected(), Integer::sum);
        drops.put(id, new Drop<>(drop.kind(), drop.size(), count));
    }

    int available(K kind) { return frozen || pending ? 0 : stock.getOrDefault(kind, 0); }
    int total() { return frozen || pending ? 0 : stock.values().stream().mapToInt(Integer::intValue).sum(); }
    boolean frozen() { return frozen; }
    void freeze() { frozen = true; }

    // Debit before any observable effect. An uncertain result must never be retried.
    boolean reserve(K kind, int count) {
        if (count <= 0 || count > available(kind)) return false;
        stock.put(kind, stock.get(kind) - count);
        pending = true;
        return true;
    }

    void tossed() { pending = false; }
}
