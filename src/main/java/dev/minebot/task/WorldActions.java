package dev.minebot.task;

import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.carpet.ActionDriver;
import dev.minebot.model.WorldSummary;
import dev.minebot.model.WorldSummary.Event;
import dev.minebot.skill.Bridge;
import dev.minebot.survival.Needs;
import dev.minebot.world.ActionGuard;
import dev.minebot.world.TargetLock;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;

/** The game-thread side of the model boundary. No entity, target lock or ticket leaves the server. */
public final class WorldActions implements AgentRun.Access {
    private static final class Group {
        final UUID owner;
        final Runner.ReturnTarget destination;
        final Map<BotId, Sample> actors = new LinkedHashMap<>();
        final Set<BlockPos> mined = new HashSet<>();
        int placed;
        Group(UUID owner, Runner.ReturnTarget destination) {
            this.owner = owner;
            this.destination = destination;
        }
    }

    private static final class Sample implements AutoCloseable {
        final TaskSlot life;
        final long version;
        final TargetLock iron;
        final TargetLock bridge;
        final Set<Event> last = EnumSet.noneOf(Event.class);
        int collected;
        boolean installed;
        boolean revoked;
        boolean construction;
        Sample(TaskSlot life, TargetLock iron, TargetLock bridge) {
            this.life = life;
            this.version = life.version();
            this.iron = iron;
            this.bridge = bridge;
        }
        @Override public void close() {
            iron.close();
            bridge.close();
            revoked = true;
        }
    }

    private final SessionManager sessions;
    private final Map<UUID, Group> groups = new LinkedHashMap<>();

    public WorldActions(SessionManager sessions) { this.sessions = sessions; }

    @Override public boolean canFollow(UUID owner) { return sessions.canFollow(owner); }

    @Override public boolean hasOrder(BotId id) {
        var slot = sessions.requireTask(id);
        return slot.active().isPresent() || slot.pending().isPresent() || slot.followPending();
    }

    @Override public void stopFixed(UUID owner, BotId id) { sessions.stop(owner, id); }

    @Override public boolean valid(UUID owner, BotId id) {
        var host = sessions.owner(id).orElse(null);
        var bot = sessions.body(id).orElse(null);
        return host != null && owner.equals(host.getUUID()) && host.isAlive() && bot != null && bot.isAlive()
                && !sessions.registry().frozen(owner, id);
    }

    @Override public void capture(UUID run, UUID owner, BotId id) {
        if (!valid(owner, id)) throw invalid();
        var host = sessions.requireOwner(id);
        var group = groups.computeIfAbsent(run, key ->
                new Group(owner, Runner.ReturnTarget.capture(host, sessions.canFollow(owner))));
        if (!group.owner.equals(owner) || group.actors.containsKey(id)) throw invalid();
        var life = sessions.requireTask(id);
        var watch = sessions.watch();
        var iron = watch.sample(host, life.sample(run), false);
        try {
            var bridge = watch.sample(host, life.sample(run), true);
            group.actors.put(id, new Sample(life, iron, bridge));
        } catch (RuntimeException failure) {
            iron.close();
            throw failure;
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("This task or its original target is no longer available.");
    }

    private Sample require(Group group, BotId id) {
        if (group == null || !valid(group.owner, id)) throw invalid();
        var actor = group.actors.get(id);
        if (actor == null || actor.life != sessions.task(id).orElse(null)) throw invalid();
        return actor;
    }

    private Set<Event> dangers(Group group, Sample actor, BotId id, ServerPlayer bot) {
        var result = EnumSet.noneOf(Event.class);
        if (sessions.guard().alert(id) != ActionGuard.Alert.NONE) result.add(Event.DANGER);
        if (ActionGuard.visibleHostile(bot)) result.add(Event.HOSTILE_NEARBY);
        if (!actor.revoked && !actor.iron.positions().isEmpty()) {
            var available = actor.iron.remaining(group.mined, 0);
            if (available.isEmpty() && !group.mined.containsAll(actor.iron.positions())) result.add(Event.TARGET_CHANGED);
            else if (!available.isEmpty() && actor.iron.occupied(bot, 0)) result.add(Event.PLAYER_ABOVE_TARGET);
        }
        if (!actor.revoked && actor.bridge.positions().size() > 1) {
            var remaining = actor.bridge.remaining(Set.of(), group.placed);
            if (remaining.isEmpty()) result.add(Event.TARGET_CHANGED);
            else if (actor.bridge.occupied(bot, group.placed)) result.add(Event.PLAYER_ABOVE_TARGET);
        }
        return result;
    }

    @Override public WorldSummary.Actor observe(UUID run, BotId id) {
        var group = groups.get(run);
        var actor = require(group, id);
        var bot = sessions.requireBody(id);
        var host = sessions.requireOwner(id);
        boolean same = host.level() == bot.level();
        int distance = same ? (int) Math.ceil(bot.distanceTo(host)) : -1;
        var danger = dangers(group, actor, id, bot);
        boolean capable = same && !actor.revoked && sessions.guard().safeToResume(id);
        int iron = capable ? actor.iron.remaining(group.mined, 0).size() : 0;
        int bridge = capable ? Math.max(0, actor.bridge.remaining(Set.of(), group.placed).size() - 1) : 0;
        return new WorldSummary.Actor((int) Math.ceil(bot.getHealth()), bot.getFoodData().getFoodLevel(),
                !Needs.mining(bot).containsKey(Needs.Kind.PICKAXE), Bridge.stock(bot), distance,
                same, iron, bridge, List.copyOf(danger));
    }

    /** Only a verified vanilla effect may advance the original target. */
    public void changed(Ticket ticket, BlockPos pos, boolean bridge) {
        var group = groups.get(ticket.requestId());
        if (group == null) return;
        var actor = group.actors.get(ticket.bot());
        if (actor == null || !actor.life.isCurrent(ticket)) return;
        if (bridge) {
            var line = actor.bridge.positions();
            if (group.placed + 1 < line.size() && line.get(group.placed + 1).equals(pos)) group.placed++;
        } else if (actor.iron.positions().contains(pos)) group.mined.add(pos.immutable());
    }

    @Override public AgentRun.Progress progress(UUID run, BotId id) {
        var actor = require(groups.get(run), id);
        var slot = actor.life;
        var totals = slot.receipts();
        if (!actor.installed || !run.equals(totals.run())) return AgentRun.Progress.idle();
        var state = slot.outcome().state();
        var phase = switch (state) {
            case RUNNING, AWAIT_CONFIRM -> AgentRun.Phase.RUNNING;
            case BLOCKED -> slot.pause().isPresent() ? AgentRun.Phase.SUPPLIES : AgentRun.Phase.BLOCKED;
            case DONE -> AgentRun.Phase.DONE;
            case FAILED -> AgentRun.Phase.FAILED;
            // Explicit stop, death and revocation have already retired this run. Local danger can replan.
            case CANCELLED -> slot.held() ? AgentRun.Phase.CANCELLED : AgentRun.Phase.BLOCKED;
            default -> AgentRun.Phase.IDLE;
        };
        String action = slot.plan().isEmpty() ? "" : slot.plan().getFirst().action();
        if (action.equals("return")) action = "return_to_owner";
        actor.collected = Math.max(actor.collected, sessions.runner().collected(run, id));
        return new AgentRun.Progress(slot.version(), phase, action, totals.broken(), totals.placed(),
                actor.collected, totals.delivered());
    }

    @Override public AgentRun.FixedOrder suspend(BotId id) {
        var slot = sessions.requireTask(id);
        var ticket = slot.active().orElse(null);
        if (ticket != null) sessions.guard().release(ticket);
        sessions.body(id).ifPresent(ActionDriver::release);
        sessions.runner().suspend(id);
        if (ticket == null || groups.containsKey(ticket.requestId())) return null;
        return new AgentRun.FixedOrder() {
            @Override public AgentRun.Progress progress() {
                if (!ticket.equals(slot.active().orElse(null))) return AgentRun.Progress.idle();
                var receipts = slot.receipts();
                var phase = slot.pause().isPresent() ? AgentRun.Phase.SUPPLIES :
                        slot.outcome().state() == Outcome.State.AWAIT_CONFIRM ? AgentRun.Phase.BLOCKED : AgentRun.Phase.RUNNING;
                String action = slot.plan().getFirst().action();
                return new AgentRun.Progress(slot.version(), phase, action, receipts.broken(), receipts.placed(),
                        sessions.runner().collected(ticket.requestId(), id), receipts.delivered());
            }

            @Override public boolean safeToResume() {
                return sessions.task(id).orElse(null) == slot && slot.pending().isEmpty()
                        && ticket.equals(slot.active().orElse(null))
                        && sessions.guard().safeToResume(id) && sessions.runner().canContinue(id);
            }

            @Override public void cancel() {
                slot.cancelOrder(ticket, "stopped after a change of orders");
            }
        };
    }

    @Override public boolean resume(UUID run, BotId id) {
        var slot = require(groups.get(run), id).life;
        if (slot.active().isEmpty()) return true;
        var ticket = slot.active().orElseThrow();
        if (!run.equals(ticket.requestId())) return false;
        if (!sessions.guard().safeToResume(id) || !sessions.runner().canContinue(id)) {
            slot.cancelOrder(ticket, "the original order is no longer safe");
            return false;
        }
        return true;
    }

    /** Prepare every actor and claim first. No member moves or emits input during this call. */
    @Override public boolean install(UUID run, UUID owner, Map<BotId, List<Step>> plans) {
        var group = groups.get(run);
        if (group == null || !group.owner.equals(owner) || plans.isEmpty()) return false;
        var tickets = new LinkedHashMap<BotId, Ticket>();
        var replacing = new HashSet<Ticket>();
        var sites = new HashSet<BlockPos>();
        boolean committed = false;
        try {
            for (var id : plans.keySet()) {
                var actor = require(group, id);
                if (!actor.installed && actor.version != actor.life.version()) return false;
                if (!sessions.guard().safeToResume(id)) return false;
                actor.life.active().ifPresent(replacing::add);
                tickets.put(id, actor.life.prepare(run));
            }
            for (var entry : plans.entrySet()) {
                var id = entry.getKey();
                var actor = require(group, id);
                var steps = entry.getValue();
                var ticket = tickets.get(id);
                if (!sessions.runner().preflight(id, steps)) return false;
                for (Step step : steps) {
                    boolean bridge = step.action().equals("bridge");
                    if (!bridge && !step.action().equals("mine_iron")) continue;
                    if (actor.revoked) return false;
                    var original = bridge ? actor.bridge : actor.iron;
                    var mined = bridge ? Set.<BlockPos>of() : group.mined;
                    int placed = bridge ? group.placed : 0;
                    var available = original.remaining(mined, placed);
                    var selected = available.stream().filter(p -> !sites.contains(p))
                            .limit(step.count() + (bridge ? 1 : 0)).toList();
                    if (selected.size() != step.count() + (bridge ? 1 : 0)) return false;
                    var bot = sessions.requireBody(id);
                    if (ActionGuard.visibleHostile(bot)) return false;
                    if (!sessions.reservations().canReplace(bot.level().dimension(), selected, replacing)) return false;
                    var target = sessions.watch().bind(original, ticket, selected, mined, placed);
                    if (bridge && !Bridge.safeSite(bot, target, 0)) return false;
                    sites.addAll(selected);
                }
            }
            if (!sessions.runner().installTeam(tickets, plans, group.destination)) return false;
            for (var id : tickets.keySet()) {
                var actor = require(group, id);
                actor.installed = true;
                actor.construction |= plans.get(id).stream()
                        .anyMatch(s -> s.action().equals("mine_iron") || s.action().equals("bridge"));
            }
            committed = true;
            return true;
        } catch (IllegalArgumentException | java.util.NoSuchElementException invalidated) {
            return false;
        } finally {
            if (!committed) tickets.forEach((id, ticket) -> {
                var actor = group.actors.get(id);
                if (actor == null) return;
                actor.life.abandon(ticket);
                actor.life.reject(ticket);
                if (actor.life.active().filter(ticket::equals).isPresent()) actor.life.stop();
            });
        }
    }

    @Override public void release(UUID run, BotId id) {
        var group = groups.get(run);
        if (group == null) return;
        var actor = group.actors.remove(id);
        if (group.actors.isEmpty()) groups.remove(run);
        if (actor == null) return;
        actor.close();
        actor.life.active().filter(t -> t.requestId().equals(run))
                .ifPresent(t -> actor.life.cancelOrder(t, "AI task stopped"));
    }

    /** A fresh area permit may never turn a prior, unapproved look into a legal target. */
    public void revokeWork(BotId id) {
        boolean cancel = false;
        for (var group : groups.values()) {
            var actor = group.actors.get(id);
            if (actor == null) continue;
            cancel |= actor.construction || !actor.installed && (!actor.iron.positions().isEmpty()
                    || !actor.bridge.positions().isEmpty());
            actor.close();
        }
        if (cancel) sessions.agents().cancel(id);
    }

    public void observeEvents() {
        for (var group : List.copyOf(groups.values())) {
            for (var item : List.copyOf(group.actors.entrySet())) {
                var id = item.getKey();
                var actor = item.getValue();
                if (!valid(group.owner, id) || sessions.task(id).orElse(null) != actor.life) continue;
                var bot = sessions.body(id).orElse(null);
                if (bot == null) continue;
                var current = dangers(group, actor, id, bot);
                for (var event : current) if (!actor.last.contains(event)) sessions.agents().event(id, event);
                actor.last.clear();
                actor.last.addAll(current);
            }
        }
    }

    @Override public void tell(UUID owner, String message) { sessions.tell(owner, message); }
}
