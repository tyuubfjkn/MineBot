package dev.minebot.task;

import dev.minebot.survival.Needs.Kind;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntFunction;
import java.util.function.Supplier;

/** One blocked step. All callbacks run on the server thread and must read current, local evidence. */
public final class SupplyPause {
    private final TaskSlot slot;
    private final UUID owner;
    private final Ticket ticket;
    private final int remaining;
    private final IntFunction<Map<Kind, Integer>> inventory;
    private final Supplier<String> invalidation;
    private String cancellation;
    private boolean notified;

    SupplyPause(TaskSlot slot, UUID owner, Ticket ticket, int remaining,
                IntFunction<Map<Kind, Integer>> inventory, Supplier<String> invalidation) {
        this.slot = slot;
        this.owner = owner;
        this.ticket = ticket;
        this.remaining = remaining;
        this.inventory = inventory;
        this.invalidation = invalidation;
    }

    public Ticket ticket() { return ticket; }

    private boolean current() { return slot.pause().orElse(null) == this; }

    public Map<Kind, Integer> gaps() {
        return current() ? inventory.apply(remaining) : Map.of();
    }

    public boolean recheck() {
        if (!current()) return false;
        String reason = invalidation.get();
        if (!current()) return false;
        if (reason == null) return true;
        cancellation = reason;
        slot.interrupt(reason);
        return false;
    }

    /** Only the caller that observed the invalidation reports its terminal receipt. */
    public String cancellation() { return cancellation; }

    /** Only a fresh request for this step earns another Ready. Both maps are from the same check. */
    public boolean notifyReady(Map<Kind, Integer> taskGaps, Map<Kind, Integer> requests) {
        if (!current()) return false;
        if (!taskGaps.isEmpty()) {
            if (!Collections.disjoint(taskGaps.keySet(), requests.keySet())) notified = false;
            return false;
        }
        if (notified) return false;
        notified = true;
        return true;
    }

    public boolean resume(UUID owner, Ticket ticket) {
        return this.owner.equals(owner) && this.ticket.equals(ticket) && recheck()
                && gaps().isEmpty() && slot.resume(this);
    }
}
