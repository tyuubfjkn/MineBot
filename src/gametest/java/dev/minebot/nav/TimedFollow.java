package dev.minebot.nav;

import dev.minebot.bot.SessionManager;
import dev.minebot.task.Outcome;
import dev.minebot.task.Ticket;
import net.minecraft.server.level.ServerPlayer;

/** Advance only the route timer, leaving the server clock and all other deadlines untouched. */
public final class TimedFollow {
    private final FollowTask movement;
    private long millis;

    public TimedFollow(SessionManager manager) {
        movement = new FollowTask(manager, () -> millis);
    }

    public Outcome tick(Ticket ticket, ServerPlayer owner, int elapsed) {
        millis += elapsed;
        return movement.tick(ticket, owner, false);
    }
}
