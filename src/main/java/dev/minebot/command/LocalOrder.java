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
        if (command.equals("ai") || command.startsWith("ai "))
            ScopedValue.where(CURRENT, new LocalOrder(sender, command)).run(run);
        else run.run();
    }

    static boolean consume(UUID player, String tail) {
        if (!CURRENT.isBound()) return false;
        var packet = CURRENT.get();
        if (packet.used || !packet.sender.equals(player)
                || !packet.command.equals(tail.isEmpty() ? "ai" : "ai " + tail)) return false;
        packet.used = true;
        return true;
    }

    // This preview has no local provider, work area or skin catalogue.
    static boolean enabled(String message) {
        return switch (message) {
            case "join", "leave", "follow", "wait", "status", "stop", "return", "retreat", "resetname" -> true;
            default -> message.startsWith("rename ") && message.split(" +").length == 2;
        };
    }
}
