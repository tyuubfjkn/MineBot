package dev.minebot.team;

import dev.minebot.bot.BotId;
import dev.minebot.bot.BotRegistry;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.Envelope;
import dev.minebot.model.IntentInput;
import dev.minebot.model.AgentDecision;
import dev.minebot.model.WorldSummary;
import dev.minebot.task.Step;
import dev.minebot.task.Ticket;
import java.util.Collections;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** Team assignment and target alias resolution. Never resolve a selector received from a provider. */
public final class Dispatcher {
    private final SessionManager sessions;

    public Dispatcher(SessionManager sessions) {
        this.sessions = sessions;
    }


    /** Allocate once, including subsequently stopped roles. Never transfer an unused share. */
    public static Map<String, Integer> shares(AgentDecision choice, WorldSummary sample) {
        var requested = new LinkedHashMap<String, Integer>();
        boolean bridge = false;
        for (String role : sample.actors().keySet()) {
            for (var step : choice.plans().get(role)) {
                if (step.action().equals("bridge")) bridge = true;
                if (isWork(step)) requested.put(role, step.count());
            }
        }
        if (requested.isEmpty()) {
            if (choice.total() != 0) throw invalid();
            return Map.of();
        }
        if (bridge && (requested.size() != 1 || choice.total() > 5)) throw invalid();
        int left = bridge ? sample.limits().bridge() : sample.limits().iron();
        if (choice.total() != 0) left = Math.min(left, choice.total());
        if (left < requested.size()) throw invalid();
        var shares = new LinkedHashMap<String, Integer>();
        // Round robin also makes "all: mine 3" on a team of two mean 2 + 1, never 3 + 3.
        for (int i = 0; i < 8 && left > 0; i++) {
            for (var request : requested.entrySet()) {
                if (request.getValue() <= i) continue;
                shares.merge(request.getKey(), 1, Integer::sum);
                if (--left == 0) break;
            }
        }
        // A step can be shorter than the declared task. Reserve later work in stable role order.
        while (choice.total() > 0 && left > 0) {
            for (var role : requested.keySet()) {
                shares.merge(role, 1, Integer::sum);
                if (--left == 0) break;
            }
        }
        return Map.copyOf(shares);
    }

    public static List<Step> validate(List<Step> proposed, WorldSummary.Role before, WorldSummary.Role now,
                                      int remaining) {
        var approved = new ArrayList<Step>();
        boolean mining = false;
        for (var step : proposed) {
            if (isWork(step)) {
                mining = step.action().equals("mine_iron");
                int n = Math.min(step.count(), remaining);
                int initial = mining ? before.actor().iron() : before.actor().bridge();
                int available = mining ? now.actor().iron() : now.actor().bridge();
                if (n < 1 || initial < n || available < n) throw invalid();
                approved.add(new Step(step.action(), "pointed", n));
            } else {
                if (step.action().equals("deliver") && !mining && now.collected() <= now.delivered())
                    throw new IllegalArgumentException("No verified drops from this task to deliver.");
                approved.add(step);
            }
        }
        return List.copyOf(approved);
    }

    private static boolean isWork(Step step) {
        return step.action().equals("mine_iron") || step.action().equals("bridge");
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Check the amount and point at a valid target inside the work area.");
    }

    // Legacy ticket API for in-process callers. The player-facing talk route uses AgentRun.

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
            throw new IllegalArgumentException("Natural language unavailable. Try /minebot command follow <name> or /minebot command stop <name>.");

        // Check every binding and session before changing even the first pending request.
        var plans = new LinkedHashMap<BotId, List<Step>>();
        int pointed = 0;
        var ids = targets.iterator();
        for (var role : input.roles().entrySet()) {
            var bot = ids.next();
            if (!sessions.registry().displayName(owner, bot).equals(role.getValue()))
                throw new IllegalArgumentException("Companion unavailable.");
            if (sessions.task(bot).isEmpty()) throw new IllegalArgumentException("Companion is offline.");
            if (input.local(role.getKey()).isPresent()) continue;
            plans.put(bot, input.authorizedSteps(role.getKey()));
            if (input.pointed(role.getKey()).isPresent()) pointed++;
        }
        if (pointed > 1) throw new IllegalArgumentException("Name one companion to mine or build.");
        if (plans.isEmpty()) throw new IllegalArgumentException("Use a local command.");

        var tickets = sessions.runner().request(owner, plans);
        try {
            sessions.requests().start(tickets, input);
            return Collections.unmodifiableMap(tickets);
        } catch (RuntimeException rejected) {
            tickets.forEach((bot, ticket) -> sessions.task(bot).ifPresent(slot -> slot.reject(ticket)));
            throw rejected;
        }
    }
}
