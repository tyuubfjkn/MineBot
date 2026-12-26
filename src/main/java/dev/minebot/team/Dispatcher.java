package dev.minebot.team;

import dev.minebot.bot.BotId;
import dev.minebot.bot.BotRegistry;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.Envelope;
import dev.minebot.model.IntentInput;
import dev.minebot.task.Step;
import dev.minebot.task.TaskSlot;
import dev.minebot.task.Ticket;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Server-thread admission of one natural language request. Local holds and queries stay in AiCommand. */
public final class Dispatcher {
    private final SessionManager sessions;

    public Dispatcher(SessionManager sessions) {
        this.sessions = sessions;
    }

    public static IntentInput input(BotRegistry registry, UUID owner, List<BotId> targets, String message) {
        String names = targets.stream().map(id -> registry.displayName(owner, id)).collect(Collectors.joining(","));
        return IntentInput.from(new Envelope(names, message));
    }

    public Map<BotId, Ticket> dispatch(UUID owner, Envelope command) {
        var targets = sessions.registry().resolve(owner, command.selector());
        return dispatch(owner, targets, input(sessions.registry(), owner, targets, command.message()));
    }

    /** Use the already parsed command when the local router has just identified the assigned roles. */
    public Map<BotId, Ticket> dispatch(UUID owner, List<BotId> targets, IntentInput input) {
        if (input.requiresClarification() || input.roles().size() != targets.size())
            throw new IllegalArgumentException("Please clarify the order.");
        if (!sessions.model().allowed(owner))
            throw new IllegalArgumentException("Natural language unavailable. Try {follow} or {stop}.");

        // Check every binding and session before changing even the first pending request.
        var slots = new LinkedHashMap<BotId, TaskSlot>();
        var pointed = new LinkedHashMap<BotId, Step>();
        var ids = targets.iterator();
        for (var role : input.roles().entrySet()) {
            var bot = ids.next();
            if (!sessions.registry().displayName(owner, bot).equals(role.getValue()))
                throw new IllegalArgumentException("Companion unavailable.");
            var slot = sessions.task(bot).orElseThrow(() -> new IllegalArgumentException("Companion is offline."));
            if (input.local(role.getKey()).isPresent()) continue;
            if (!sessions.guard().safeToResume(bot)) throw new IllegalArgumentException("We cannot work safely here.");
            slots.put(bot, slot);
            input.pointed(role.getKey()).ifPresent(step -> pointed.put(bot, step));
        }
        if (pointed.size() > 1) throw new IllegalArgumentException("Name one companion to mine or build.");
        if (slots.isEmpty()) throw new IllegalArgumentException("Use a local command.");

        var tickets = new LinkedHashMap<BotId, Ticket>();
        var request = UUID.randomUUID();
        try {
            slots.forEach((id, slot) -> tickets.put(id, slot.begin(request)));
            pointed.forEach((bot, step) -> capture(tickets.get(bot), step));
            sessions.requests().start(tickets, input);
            return Collections.unmodifiableMap(tickets);
        } catch (RuntimeException rejected) {
            tickets.forEach((bot, ticket) -> slots.get(bot).reject(ticket));
            throw rejected;
        }
    }

    private void capture(Ticket ticket, Step step) {
        var player = sessions.owner(ticket.bot()).orElseThrow(() -> new IllegalArgumentException("Companion is offline."));
        boolean bridge = step.action().equals("bridge_preview");
        var lock = bridge ? sessions.watch().lockBridge(player, ticket, step.count())
                : sessions.watch().lockIron(player, ticket, step.count());
        if (lock.isEmpty()) throw new IllegalArgumentException(bridge
                ? "Point at a safe edge in the permitted work area."
                : "Point at visible iron ore in the permitted work area.");
    }
}
