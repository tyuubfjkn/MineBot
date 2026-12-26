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
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** Server thread only. Fixed orders and resolved plans share acceptance, preparation and execution. */
public final class Runner {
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
            if (share == 0 || vein != null && start >= vein.size()) {
                messages.add(name + " · No ore assigned.");
                continue;
            }
            if (slot == null || !sessions.guard().safeToResume(id)) {
                messages.add(name + " · Offline or unsafe to mine.");
                continue;
            }
            var ticket = slot.begin(request);
            try {
                var player = sessions.owner(id).orElseThrow(Runner::invalid);
                var lock = sessions.watch().lockIron(player, ticket, total).orElseThrow(() ->
                        new IllegalArgumentException("Point at visible iron ore within the permitted work area."));
                if (vein == null) vein = lock.positions();
                if (!lock.assign(ticket, vein, start, Math.min(assigned, vein.size()))) throw invalid();
                var step = new Step("mine_iron", "pointed", lock.positions().size());
                messages.add(name + " · " + accept(slot, ticket, List.of(step)));
                accepted++;
            } catch (IllegalArgumentException denied) {
                messages.add(name + " · " + denied.getMessage());
            } finally {
                slot.reject(ticket);
            }
        }
        var receipt = String.join("\n", messages);
        if (accepted == 0) throw new IllegalArgumentException(receipt);
        return receipt;
    }

    /** A fixed command samples the owner's aim exactly here, prior to installation. */
    public String issue(UUID owner, BotId id, Step step) {
        sessions.registry().binding(owner, id);
        var slot = sessions.task(id).orElseThrow(() -> new IllegalArgumentException("Companion is offline."));
        if (step.action().equals("deliver")) {
            // Do not cancel a running task for an impossible local handoff.
            work.apply(id).balance(sessions.body(id).orElseThrow());
            if (!sessions.guard().allowHandoff(id, null)) throw handoff();
        }
        if (!sessions.guard().safeToResume(id)) throw new IllegalArgumentException("We cannot work safely here.");
        var ticket = slot.begin(UUID.randomUUID());
        if (!ticket.equals(slot.pending().orElse(null))) throw invalid();
        var player = sessions.owner(id).orElseThrow(() -> new IllegalArgumentException("Companion is offline."));
        if (step.action().equals("mine_iron")) sessions.watch().lockIron(player, ticket, step.count());
        if (step.action().equals("bridge")) sessions.watch().lockBridge(player, ticket, step.count());
        return accept(slot, ticket, List.of(step));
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
                        else if (deliver || steps.size() > 1 && target.positions().size() < step.count())
                            throw invalid();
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
            return start(slot, ticket, job);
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
