package dev.minebot.skill;

import dev.minebot.task.TaskSlot;
import dev.minebot.task.Ticket;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** Exact remaining segment shown privately to the owner. */
public record BridgePreview(UUID owner, Ticket ticket, BlockPos first, BlockPos last, Direction direction,
                            int count, long sentAt) {
    boolean expired(long now) {
        long elapsed = now - sentAt;
        return elapsed < 0 || elapsed >= 30_000;
    }

    boolean confirm(TaskSlot slot, UUID sender, Ticket latest, long now) {
        return owner.equals(sender) && ticket.equals(latest) && !expired(now) && slot.confirmBridge(ticket);
    }

    public String describe(String name) {
        return "Bridge " + direction.getName() + " from (" + first.toShortString() + ") to ("
                + last.toShortString() + "), " + count + " cobblestone. Use /minebot command confirm " + name + " within 30 seconds.";
    }
}
