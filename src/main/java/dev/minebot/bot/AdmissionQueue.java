package dev.minebot.bot;

import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.function.BiConsumer;

/** World-thread queue for ordinary joins. Death recovery is serviced separately, before this queue. */
final class AdmissionQueue {
    private final LinkedHashMap<BotId, UUID> pending = new LinkedHashMap<>();

    boolean offer(UUID owner, BotId id) { return pending.putIfAbsent(id, owner) == null; }
    boolean contains(BotId id) { return pending.containsKey(id); }
    void remove(BotId id) { pending.remove(id); }
    void cancel(UUID owner) { pending.values().removeIf(owner::equals); }

    void advance(BiConsumer<UUID, BotId> admit) {
        for (int count = 0; count < 2 && !pending.isEmpty(); count++) {
            var next = pending.pollFirstEntry();
            admit.accept(next.getValue(), next.getKey());
        }
    }
}
