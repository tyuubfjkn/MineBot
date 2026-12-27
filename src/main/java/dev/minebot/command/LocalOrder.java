package dev.minebot.command;

import java.util.UUID;

/** Allow a local order only once, inside the player's own command packet. */
public final class LocalOrder {
    private static final ScopedValue<LocalOrder> CURRENT = ScopedValue.newInstance();
    private final UUID sender;
    private final String command;
    private boolean used;

    private LocalOrder(UUID sender, String command) {
        this.sender = sender;
        this.command = command;
    }

    public static void fromPacket(UUID sender, String command, Runnable run) {
        // A nested packet, even one for another command, cannot inherit a pending ai order.
        ScopedValue.where(CURRENT, new LocalOrder(sender, command)).run(run);
    }

    static boolean consume(UUID player, String tail) {
        if (!CURRENT.isBound()) return false;
        var packet = CURRENT.get();
        if (packet.used || !packet.sender.equals(player)
                || !packet.command.equals(tail.isEmpty() ? "ai" : "ai " + tail)) return false;
        packet.used = true;
        return true;
    }
}
