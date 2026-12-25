package dev.minebot.task;

import dev.minebot.survival.Needs.Kind;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.IntFunction;

/** One blocked step. All callbacks run on the server thread and must read current, local evidence. */
public final class SupplyPause {
    private final TaskSlot slot;
    private final UUID owner;
    private final Ticket ticket;
    private final int remaining;
    private final IntFunction<Map<Kind, Integer>> inventory;
    private final BooleanSupplier valid;
    private boolean notified;

    SupplyPause(TaskSlot slot, UUID owner, Ticket ticket, int remaining,
                IntFunction<Map<Kind, Integer>> inventory, BooleanSupplier valid) {
        this.slot = slot;
        this.owner = owner;
        this.ticket = ticket;
        this.remaining = remaining;
        this.inventory = inventory;
        this.valid = valid;
    }

    public Ticket ticket() { return ticket; }

    private boolean current() { return slot.pause().orElse(null) == this; }

    public Map<Kind, Integer> gaps() {
        return current() ? inventory.apply(remaining) : Map.of();
    }

    public boolean recheck() {
        if (!current()) return false;
        boolean safe = valid.getAsBoolean();
        if (!current()) return false;
        if (!safe) slot.interrupt("the original task is no longer safe or valid");
        return safe;
    }

    public boolean notifyReady() {
        if (notified || !current() || !gaps().isEmpty()) return false;
        notified = true;
        return true;
    }

    public boolean resume(UUID owner, Ticket ticket) {
        return this.owner.equals(owner) && this.ticket.equals(ticket) && recheck()
                && gaps().isEmpty() && slot.resume(this);
    }
}
