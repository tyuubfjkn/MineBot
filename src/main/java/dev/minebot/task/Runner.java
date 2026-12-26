package dev.minebot.task;

import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.nav.FollowTask;
import dev.minebot.skill.Bridge;
import dev.minebot.skill.Deliver;
import dev.minebot.skill.MineIron;
import dev.minebot.skill.MiningDrops;
import dev.minebot.task.Outcome.State;
import dev.minebot.world.Observation;
import dev.minebot.world.TargetLock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** Server thread only. Fixed orders and resolved plans share acceptance, preparation and execution. */
public final class Runner {
    private static final String STOPPED = " Previous construction, mining or delivery stopped for safety.";
    private static final String NO_ORE = "No ore assigned.";
    private enum Phase { IDLE, NEXT, STARTED }

    /** Owned by the online session. Receipts survive a change of task but never a new lifetime. */
    public static final class Work {
        private final FollowTask movement;
        private TargetLock target;
        private MiningDrops drops;
        private MineIron mining;
        private Bridge bridge;
        private Deliver delivery;
        private Phase phase = Phase.IDLE;

        public Work(SessionManager sessions) { movement = new FollowTask(sessions); }

        public void forgetDrops() { drops = null; }

        public boolean searching() { return movement.searching(); }

        public void release(TaskSlot slot) {
            movement.clear();
            if (slot.pause().isPresent() || slot.outcome().state() == State.AWAIT_CONFIRM) return;
            if (phase == Phase.STARTED) phase = Phase.NEXT;
            mining = null;
            bridge = null;
            delivery = null;
            if (slot.active().isEmpty()) {
                phase = Phase.IDLE;
                target = null;
            }
        }

        private int balance(ServerPlayer bot) {
            int n = drops == null ? 0 : drops.deliverable(bot);
            if (n == 0) throw new IllegalArgumentException("No verified mining drops to deliver.");
            return n;
        }
    }

    private final SessionManager sessions;
    private final Function<BotId, Work> work;

    public Runner(SessionManager sessions, Function<BotId, Work> work) {
        this.sessions = sessions;
        this.work = work;
    }

    /** Fixed team order. Never transfer an unavailable worker's share or enlarge the original sample. */
    public String mineTogether(UUID owner, List<BotId> ids, int total) {
        if (total < 1 || total > 8 || ids.isEmpty() || Set.copyOf(ids).size() != ids.size()) throw invalid();
        for (var id : ids) sessions.registry().binding(owner, id);
        var request = UUID.randomUUID();
        var messages = new ArrayList<String>();
        List<BlockPos> vein = null;
        int assigned = 0;
        int accepted = 0;
        for (int i = 0; i < ids.size(); i++) {
            var id = ids.get(i);
            String name = sessions.registry().displayName(owner, id);
            var slot = sessions.task(id).orElse(null);
            int share = total / ids.size() + (i < total % ids.size() ? 1 : 0);
            int start = assigned;
            assigned += share;
            boolean unassigned = share == 0 || vein != null && start >= vein.size();
            if (unassigned || slot == null || !sessions.guard().safeToResume(id)) {
                // A named change of orders withdraws hazardous work even without a new assignment.
                boolean stopped = slot != null && slot.refuse(slot.prepare(request));
                String reason = unassigned ? NO_ORE : "Offline or unsafe to mine.";
                messages.add(name + " · " + reason + (stopped ? STOPPED : ""));
                continue;
            }
            var ticket = slot.prepare(request);
            try {
                var order = new Step("mine_iron", "pointed", total);
                var lock = capture(ticket, order, false);
                if (vein == null) {
                    vein = lock.positions();
                    // Earlier unavailable workers still count toward the offset of this first sample.
                    if (start >= vein.size()) throw new IllegalArgumentException(NO_ORE);
                }
                if (!slot.promote(ticket, List.of(order))) throw invalid();
                if (!lock.assign(ticket, vein, start, Math.min(assigned, vein.size()))) throw invalid();
                var step = new Step("mine_iron", "pointed", lock.positions().size());
                messages.add(name + " · " + accept(slot, ticket, List.of(step)));
                accepted++;
            } catch (IllegalArgumentException denied) {
                messages.add(name + " · " + denied.getMessage() + (slot.refuse(ticket) ? STOPPED : ""));
            } catch (RuntimeException failure) {
                slot.refuse(ticket);
                throw failure;
            } finally {
                slot.reject(ticket);
            }
        }
        var receipt = String.join("\n", messages);
        if (accepted == 0) throw new IllegalArgumentException(receipt);
        return receipt;
    }

    public String issue(UUID owner, BotId id, Step step) {
        var steps = List.of(step);
        var ticket = admit(owner, Map.of(id, steps), true).get(id);
        return accept(sessions.task(id).orElseThrow(Runner::invalid), ticket, steps);
    }

    /** The caller supplies the server-side allowlist, never a plan received from the provider. */
    public Map<BotId, Ticket> request(UUID owner, Map<BotId, List<Step>> plans) {
        return admit(owner, plans, false);
    }

    /** Check all recipients and sample each target once before replacing any pending request. */
    private Map<BotId, Ticket> admit(UUID owner, Map<BotId, List<Step>> plans, boolean fixed) {
        var slots = new LinkedHashMap<BotId, TaskSlot>();
        for (var id : plans.keySet()) {
            sessions.registry().binding(owner, id);
            slots.put(id, sessions.task(id).orElseThrow(() -> new IllegalArgumentException("Companion is offline.")));
        }
        var request = UUID.randomUUID();
        var tickets = new LinkedHashMap<BotId, Ticket>();
        try {
            slots.forEach((id, slot) -> tickets.put(id, slot.prepare(request)));
            for (var id : slots.keySet())
                if (!sessions.guard().safeToResume(id)) throw new IllegalArgumentException("We cannot work safely here.");
            tickets.forEach((id, ticket) -> check(ticket, plans.get(id), fixed));
            tickets.forEach((id, ticket) -> {
                if (!slots.get(id).promote(ticket, plans.get(id))) throw invalid();
            });
            return tickets;
        } catch (RuntimeException refusal) {
            boolean stopped = false;
            for (var ticket : tickets.values()) {
                var slot = slots.get(ticket.bot());
                stopped |= slot.refuse(ticket);
                slot.reject(ticket);
            }
            if (stopped && refusal instanceof IllegalArgumentException)
                throw new IllegalArgumentException(refusal.getMessage() + STOPPED);
            throw refusal;
        }
    }

    private void check(Ticket ticket, List<Step> plan, boolean fixed) {
        boolean mines = false;
        for (var step : plan) {
            switch (step.action()) {
                case "mine_iron", "bridge", "bridge_preview" -> {
                    capture(ticket, step, plan.size() > 1);
                    mines = step.action().equals("mine_iron");
                }
                case "deliver" -> {
                    var id = ticket.bot();
                    if (!mines) work.apply(id).balance(sessions.body(id).orElseThrow());
                    if (fixed && !sessions.guard().allowHandoff(id, null)) throw handoff();
                }
            }
        }
    }

    private TargetLock capture(Ticket ticket, Step step, boolean compound) {
        var player = sessions.owner(ticket.bot()).orElseThrow(Runner::invalid);
        if (step.action().equals("mine_iron")) {
            var lock = sessions.watch().lockIron(player, ticket, step.count()).orElseThrow(() ->
                    new IllegalArgumentException("Point at visible iron ore within the permitted work area."));
            checkQuantity(lock, step.count(), compound);
            return lock;
        }
        var lock = sessions.watch().lockBridge(player, ticket, step.count()).orElseThrow(() ->
                new IllegalArgumentException("Point at a safe edge inside the permitted work area."));
        if (!Bridge.validStructure(player.level(), lock, 0))
            throw new IllegalArgumentException("Check the solid edge, empty span and work area.");
        return lock;
    }

    private static void checkQuantity(TargetLock lock, int count, boolean compound) {
        if (compound && lock.positions().size() < count)
            throw new IllegalArgumentException("Only " + lock.positions().size()
                    + " iron ore visible and permitted. This plan needs " + count + ".");
    }

    /** Call only for an already authorized request. Reject stale replies without touching the new one. */
    public boolean install(Ticket ticket, List<Step> steps) {
        if (ticket == null) return false;
        var slot = sessions.task(ticket.bot()).orElse(null);
        if (slot == null || !ticket.equals(slot.pending().orElse(null))) return false;
        try {
            tell(ticket.bot(), accept(slot, ticket, steps));
            return true;
        } catch (IllegalArgumentException refusal) {
            tell(ticket.bot(), refusal.getMessage());
            return false;
        }
    }

    private String accept(TaskSlot slot, Ticket ticket, List<Step> steps) {
        var id = ticket.bot();
        var job = work.apply(id);
        try {
            if (steps == null || steps.isEmpty() || steps.size() > 3) throw invalid();
            var plan = new ArrayList<Step>();
            TargetLock target = null;
            boolean deliver = false;
            for (var step : steps) {
                if (step == null || step.action() == null) throw invalid();
                boolean last = plan.size() == steps.size() - 1;
                switch (step.action()) {
                    case "return", "return_to_owner", "follow", "retreat", "deliver" -> {
                        if (!"owner".equals(step.target()) || step.count() != 0) throw invalid();
                        if (!last && (step.action().equals("follow") || step.action().equals("retreat")))
                            throw invalid();
                        if (step.action().equals("deliver")) {
                            if (deliver) throw invalid();
                            deliver = true;
                        }
                    }
                    case "mine_iron", "bridge", "bridge_preview" -> {
                        boolean bridge = !step.action().equals("mine_iron");
                        if (!"pointed".equals(step.target()) || target != null || bridge && !last
                                || step.count() < 1 || step.count() > (bridge ? 5 : 8)) throw invalid();
                        target = sessions.watch().pendingTarget(ticket, bridge, step.count()).orElseThrow(() ->
                                new IllegalArgumentException(bridge
                                        ? "Point at a safe edge inside the permitted work area."
                                        : "Point at visible iron ore within the permitted work area."));
                        if (bridge) step = new Step("bridge", "pointed", step.count());
                        else if (deliver) throw invalid();
                        else checkQuantity(target, step.count(), steps.size() > 1);
                    }
                    default -> throw invalid();
                }
                plan.add(step);
            }
            if (!sessions.guard().safeToResume(id)) throw new IllegalArgumentException("We cannot work safely here.");
            if (plan.getFirst().action().equals("deliver")) {
                job.balance(sessions.body(id).orElseThrow());
                if (!sessions.guard().allowHandoff(id, null)) throw handoff();
            }
            if (!slot.accept(ticket, plan)) throw invalid();
            job.target = target;
            String message = start(slot, ticket, job);
            // A return before mining starts a new trip too. Direct mining replaces drops only after its claim.
            if (plan.stream().skip(1).anyMatch(step -> step.action().equals("mine_iron"))) job.forgetDrops();
            return message;
        } catch (IllegalArgumentException failure) {
            slot.reject(ticket);
            slot.finish(ticket, State.BLOCKED, failure.getMessage());
            throw failure;
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid plan or missing original target.");
    }

    private static IllegalArgumentException handoff() {
        return new IllegalArgumentException("Come within 3.5 blocks and clear the way for a safe handoff.");
    }

    private String start(TaskSlot slot, Ticket t, Work job) {
        var id = t.bot();
        var step = slot.plan().getFirst();
        if (!slot.isCurrent(t) || !sessions.guard().safeToResume(id))
            throw new IllegalArgumentException("We cannot work safely here.");
        job.phase = Phase.STARTED;
        return switch (step.action()) {
            case "mine_iron" -> {
                var drops = new MiningDrops(t);
                job.mining = new MineIron(sessions, job.movement, drops);
                if (!job.mining.claim(t, job.target, 0))
                    throw new IllegalArgumentException("The ore is already reserved.");
                // Rejected claims must not consume a previous order's verified pickup balance.
                job.drops = drops;
                yield "Mining up to " + job.target.positions().size() + " iron ore.";
            }
            case "deliver" -> {
                int count = job.balance(sessions.body(id).orElseThrow());
                if (!sessions.guard().allowHandoff(id, t)) throw handoff();
                slot.deliveryAmount(t, count);
                job.delivery = new Deliver(sessions, job.drops);
                yield "Preparing to toss " + Deliver.quantity(count) + ".";
            }
            case "bridge" -> {
                job.bridge = new Bridge(sessions, job.movement, job.target, () -> System.nanoTime() / 1_000_000);
                yield preview(id);
            }
            case "return", "return_to_owner" -> "Returning to you.";
            case "retreat" -> "Retreating with you.";
            case "follow" -> "Following you.";
            default -> throw invalid();
        };
    }

    public String resume(BotId id) {
        var job = work.apply(id);
        if (job.mining != null) {
            var slot = sessions.task(id).orElseThrow();
            var ticket = slot.active().orElseThrow();
            if (!job.mining.claim(ticket, job.target, slot.outcome().completed())) {
                slot.finish(ticket, State.BLOCKED, "The ore is already reserved.");
                throw new IllegalArgumentException("The ore is already reserved.");
            }
        }
        return preview(id);
    }

    public String preview(BotId id) {
        var slot = sessions.task(id).orElseThrow();
        var bridge = work.apply(id).bridge;
        if (bridge == null) return null;
        var bot = sessions.body(id).orElseThrow();
        var owner = sessions.owner(id).orElseThrow();
        var view = Observation.local(bot.position(), owner.position(), "", Set.of(), null);
        var preview = bridge.preview(slot.active().orElseThrow(), view, slot.plan().getFirst().count());
        return preview == null ? "Paused for cobblestone."
                : preview.describe(sessions.registry().displayName(owner.getUUID(), id));
    }

    public String confirm(UUID owner, BotId id) {
        sessions.registry().binding(owner, id);
        var ticket = sessions.task(id).flatMap(TaskSlot::active).orElse(null);
        if (ticket == null || work.apply(id).bridge == null || !work.apply(id).bridge.confirm(owner, ticket))
            throw new IllegalArgumentException("No valid bridge preview. Check the site and supplies.");
        return "Bridge confirmed.";
    }

    /** One dispatch per server tick, including when a skill synchronously finishes or gets cancelled. */
    public Outcome tick(BotId id) {
        var slot = sessions.task(id).orElse(null);
        if (slot == null) return new Outcome(State.CANCELLED, "offline", 0);
        var job = work.apply(id);
        if (job.drops != null) job.drops.verify(sessions.body(id).orElseThrow());
        var ticket = slot.active().orElse(null);
        if (job.phase == Phase.IDLE || ticket == null || slot.pause().isPresent()) return slot.outcome();
        if (job.phase == Phase.NEXT) {
            try {
                tell(id, start(slot, ticket, job));
            } catch (IllegalArgumentException failure) {
                slot.finish(ticket, State.BLOCKED, failure.getMessage());
                tell(id, failure.getMessage());
            }
            return slot.outcome();
        }
        if (job.bridge != null) return job.bridge.tick(ticket);
        if (!slot.isCurrent(ticket)) return slot.outcome();
        var step = slot.plan().getFirst();
        var owner = sessions.owner(id).orElseThrow();
        switch (step.action()) {
            case "follow", "retreat" -> job.movement.tick(ticket, owner, false);
            case "return", "return_to_owner" -> job.movement.tick(ticket, owner, true);
            case "deliver" -> job.delivery.tick(ticket, owner);
            case "mine_iron" -> job.mining.tick(ticket, job.target, step.count());
            default -> throw new IllegalStateException("Unknown installed skill");
        }
        return slot.outcome();
    }

    /** Private to the current owner. Never append this to a bystander's safety warning. */
    public String miningProgress(BotId id) {
        var slot = sessions.task(id).orElse(null);
        var mining = slot == null ? null : work.apply(id).mining;
        return mining == null ? "" : mining.progress(slot);
    }

    private void tell(BotId id, String message) {
        sessions.owner(id).ifPresent(owner -> owner.sendSystemMessage(Component.literal(
                sessions.registry().displayName(owner.getUUID(), id) + " · " + message)));
    }
}
