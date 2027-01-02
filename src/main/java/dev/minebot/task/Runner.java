package dev.minebot.task;

import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.nav.FollowTask;
import dev.minebot.skill.Bridge;
import dev.minebot.skill.Deliver;
import dev.minebot.skill.MineIron;
import dev.minebot.skill.MiningDrops;
import dev.minebot.survival.Needs;
import dev.minebot.task.Outcome.State;
import dev.minebot.world.Observation;
import dev.minebot.world.TargetLock;
import dev.minebot.world.WorldWatch;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;

/** Server thread only. Fixed orders and resolved plans share acceptance, preparation and execution. */
public final class Runner {
    private static final String STOPPED = " Previous construction, mining or delivery stopped for safety.";
    private static final String NO_ORE = "No ore assigned.";
    private enum Phase { IDLE, NEXT, STARTED }

    /** For non-survival owners take one snapshot when the request arrives. */
    record ReturnTarget(boolean fixed, Optional<BlockPos> landing) {
        static ReturnTarget capture(ServerPlayer owner, boolean canFollow) {
            return new ReturnTarget(!canFollow, canFollow ? Optional.empty() : WorldWatch.localCamp(owner));
        }
    }

    /** Owned by the online session. Receipts survive a change of task but never a new lifetime. */
    public static final class Work {
        private final FollowTask movement;
        private TargetLock target;
        private MiningDrops drops;
        private MineIron mining;
        private Bridge bridge;
        private Deliver delivery;
        private Phase phase = Phase.IDLE;
        private int holdTicks;
        private BlockPos rally;
        private UUID automatic;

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
                rally = null;
                target = null;
                automatic = null;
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

    private static final class OreShare {
        final String name;
        final TaskSlot slot;
        final Ticket ticket;
        final int start, end;
        TargetLock lock;
        boolean stopped;
        String reply;

        OreShare(String name, TaskSlot slot, UUID request, int start, int end) {
            this.name = name;
            this.slot = slot;
            this.ticket = slot == null ? null : slot.prepare(request);
            this.start = start;
            this.end = end;
        }
    }

    /** Fixed team order. Never transfer an unavailable worker's share or enlarge the original sample. */
    public String mineTogether(UUID owner, List<BotId> ids, int total) {
        if (total < 1 || total > 8 || ids.isEmpty() || Set.copyOf(ids).size() != ids.size()) throw invalid();
        for (var id : ids) sessions.registry().binding(owner, id);
        var request = UUID.randomUUID();
        var shares = new ArrayList<OreShare>();
        var order = new Step("mine_iron", "pointed", total);
        List<BlockPos> vein = null;
        int assigned = 0;
        try {
            // Capture the original view per worker before releasing any old inputs.
            for (int i = 0; i < ids.size(); i++) {
                var id = ids.get(i);
                int count = total / ids.size() + (i < total % ids.size() ? 1 : 0);
                var share = new OreShare(sessions.registry().displayName(owner, id),
                        sessions.task(id).orElse(null), request, assigned, assigned + count);
                shares.add(share);
                assigned += count;
                if (count == 0 || vein != null && share.start >= vein.size()) share.reply = NO_ORE;
                else if (share.slot == null || !sessions.guard().safeToResume(id))
                    share.reply = "Offline or unsafe to mine.";
                else {
                    try {
                        share.lock = capture(share.ticket, order, false);
                        if (vein == null) vein = share.lock.positions();
                        if (share.start >= vein.size()) share.reply = NO_ORE;
                    } catch (IllegalArgumentException denied) {
                        share.reply = denied.getMessage();
                    }
                }
            }
            // Refuse the whole selection before retiring any order or releasing any site.
            var releasing = new java.util.HashSet<Ticket>();
            for (var share : shares) {
                if (share.reply != null && !NO_ORE.equals(share.reply))
                    throw new IllegalArgumentException(share.name + " · " + share.reply);
                if (share.slot == null) throw new IllegalArgumentException("Companion is offline.");
                share.slot.active().ifPresent(releasing::add);
            }
            for (var share : shares) {
                if (share.reply != null) continue;
                var id = share.ticket.bot();
                if (vein == null || !share.lock.positions().equals(vein)) throw invalid();
                var dimension = sessions.body(id).orElseThrow(Runner::invalid).level().dimension();
                if (!sessions.reservations().canReplace(dimension,
                        vein.subList(share.start, Math.min(share.end, vein.size())), releasing))
                    throw new IllegalArgumentException("The ore is already reserved.");
            }
            // Even a worker assigned no ore can hold the very site a teammate now needs.
            for (var share : shares) {
                share.stopped = share.slot.withdrawEffects(share.ticket);
                if (share.stopped) sessions.agents().cancel(share.ticket.bot());
            }

            var messages = new ArrayList<String>();
            for (var share : shares) {
                if (share.reply == null) {
                    share.reply = startShare(share, vein, order);
                    sessions.agents().cancel(share.ticket.bot());
                }
                messages.add(share.name + " · " + share.reply + (share.stopped ? STOPPED : ""));
            }
            return messages.size() <= 8 ? String.join("\n", messages) :
                    "Assigned up to " + total + " blocks across the team. Check /minebot bot status.";
        } finally {
            for (var share : shares) {
                if (share.slot != null) share.slot.abandon(share.ticket);
            }
        }
    }

    private String startShare(OreShare share, List<BlockPos> vein, Step order) {
        var ticket = share.ticket;
        var id = ticket.bot();
        if (!share.lock.positions().equals(vein) || !sessions.guard().safeToResume(id)) throw invalid();
        int end = Math.min(share.end, vein.size());
        var dimension = sessions.body(id).orElseThrow(Runner::invalid).level().dimension();
        // A rejected claim must leave a harmless pending follow in place.
        if (!sessions.reservations().available(dimension, vein.subList(share.start, end)))
            throw new IllegalArgumentException("The ore is already reserved.");
        if (!share.slot.promote(ticket, List.of(order)) || !share.lock.assign(ticket, vein, share.start, end))
            throw invalid();
        var step = new Step("mine_iron", "pointed", share.lock.positions().size());
        return accept(share.slot, ticket, List.of(step));
    }

    public String issue(UUID owner, BotId id, Step step) {
        var steps = List.of(step);
        var ticket = admit(owner, Map.of(id, steps), true).get(id);
        String result = accept(sessions.task(id).orElseThrow(Runner::invalid), ticket, steps);
        sessions.agents().cancel(id);
        return result;
    }

    /** Fixed multi-body orders must pass every local check before changing the first slot. */
    public String issueTogether(UUID owner, List<BotId> ids, String verb) {
        if (!Set.of("deliver", "follow", "return", "retreat").contains(verb)) throw invalid();
        var plan = List.of(new Step(verb, "owner", 0));
        var requested = new LinkedHashMap<BotId, List<Step>>();
        for (var id : ids) requested.put(id, plan);
        var tickets = admit(owner, requested, true);
        var messages = new ArrayList<String>();
        for (var id : ids) {
            var answer = accept(sessions.task(id).orElseThrow(Runner::invalid), tickets.get(id), plan);
            sessions.agents().cancel(id);
            messages.add(sessions.registry().displayName(owner, id) + " · " + answer);
        }
        return ids.size() <= 8 ? String.join("\n", messages)
                : "Accepted by " + ids.size() + " companions. Check /minebot bot status.";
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
            if (fixed && plans.get(id).stream().anyMatch(step -> "follow".equals(step.action())))
                requireFollow(owner);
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
                if (!slots.get(id).promote(ticket, plans.get(id), fixed)) throw invalid();
            });
            return tickets;
        } catch (RuntimeException refusal) {
            boolean stopped = false;
            for (var ticket : tickets.values()) {
                var slot = slots.get(ticket.bot());
                if (fixed) slot.abandon(ticket);
                else stopped |= slot.refuse(ticket);
                slot.reject(ticket);
            }
            if (stopped && refusal instanceof IllegalArgumentException)
                throw new IllegalArgumentException(refusal.getMessage() + STOPPED);
            throw refusal;
        }
    }

    private void requireFollow(UUID owner) {
        if (!sessions.canFollow(owner))
            throw new IllegalArgumentException("Only owners in survival mode can order continuous follow.");
    }

    private void check(Ticket ticket, List<Step> plan, boolean fixed) {
        boolean mines = false;
        for (var step : plan) {
            switch (step.action()) {
                case "mine_iron", "bridge", "bridge_preview" -> {
                    var target = capture(ticket, step, plan.size() > 1);
                    mines = step.action().equals("mine_iron");
                    if (!fixed) break;
                    var id = ticket.bot();
                    var body = sessions.body(id).orElseThrow(Runner::invalid);
                    if (mines) {
                        var replaced = sessions.task(id).flatMap(TaskSlot::active).map(Set::of).orElse(Set.of());
                        if (!sessions.reservations().canReplace(body.level().dimension(), target.positions(), replaced))
                            throw new IllegalArgumentException("The ore is already reserved.");
                    } else if (target.occupied(body, 0) || !Bridge.safeSite(body, target, 0)) {
                        throw new IllegalArgumentException("The bridge site is unsafe or occupied.");
                    } else {
                        // An idle builder can pause for supplies. Replacing work requires a real preview.
                        var slot = sessions.task(id).orElseThrow(Runner::invalid);
                        if (slot.active().isPresent() || slot.pending().isPresent() || sessions.agents().assigned(id)) {
                            var missing = Needs.bridge(step.count(), Bridge.stock(body));
                            if (!missing.isEmpty()) throw new IllegalArgumentException(Needs.describe(missing));
                        }
                    }
                }
                case "deliver" -> {
                    var id = ticket.bot();
                    if (!mines) work.apply(id).balance(sessions.requireBody(id));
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

    boolean preflight(BotId id, List<Step> plan) {
        if (plan == null || plan.isEmpty() || plan.size() > 3 || !sessions.guard().safeToResume(id)) return false;
        int workSteps = 0;
        boolean mined = false, delivered = false;
        for (int index = 0; index < plan.size(); index++) {
            var step = plan.get(index);
            if (!dev.minebot.survival.LawPolicy.order(step)) return false;
            if (step.action().equals("follow") && !sessions.canFollow(sessions.requireOwner(id).getUUID())) return false;
            boolean last = index + 1 == plan.size();
            switch (step.action()) {
                case "mine_iron", "bridge" -> {
                    boolean bridge = step.action().equals("bridge");
                    if (++workSteps > 1 || delivered || step.count() < 1 || step.count() > (bridge ? 5 : 8)
                            || !"pointed".equals(step.target()) || bridge && !last) return false;
                    mined = !bridge;
                }
                case "hold" -> { }
                case "deliver" -> {
                    if (delivered || step.count() != 0 || !"owner".equals(step.target())) return false;
                    if (!mined) work.apply(id).balance(sessions.requireBody(id));
                    if (index == 0 && !sessions.guard().allowHandoff(id, null)) return false;
                    delivered = true;
                }
                default -> {
                    if (!"owner".equals(step.target()) || step.count() != 0
                            || !last && (step.action().equals("follow") || step.action().equals("retreat"))) return false;
                }
            }
        }
        return true;
    }

    /** Every preflight has succeeded. No game input is scheduled until the next server tick. */
    boolean installTeam(Map<BotId, Ticket> tickets, Map<BotId, List<Step>> plans, ReturnTarget destination) {
        for (var entry : tickets.entrySet()) {
            var id = entry.getKey();
            var slot = sessions.task(id).orElseThrow(Runner::invalid);
            if (!slot.promote(entry.getValue(), plans.get(id))) return false;
        }
        for (var entry : tickets.entrySet()) {
            var id = entry.getKey();
            var slot = sessions.task(id).orElseThrow(Runner::invalid);
            accept(slot, entry.getValue(), plans.get(id), Optional.of(destination));
        }
        return tickets.entrySet().stream().allMatch(e -> sessions.task(e.getKey()).flatMap(TaskSlot::active)
                .filter(e.getValue()::equals).isPresent());
    }

    int collected(UUID run, BotId id) {
        var drops = work.apply(id).drops;
        return drops == null ? 0 : drops.collected(run);
    }

    void suspend(BotId id) {
        work.apply(id).movement.clear();
    }

    boolean canContinue(BotId id) {
        var job = work.apply(id);
        var slot = sessions.task(id).orElse(null);
        if (slot == null) return false;
        if (slot.pause().isPresent()) return slot.pause().orElseThrow().recheck();
        if (job.target == null || slot.plan().isEmpty()) return true;
        var step = slot.plan().getFirst();
        int done = slot.outcome().completed();
        if (step.action().equals("bridge")) return job.target.validBridge(done)
                && sessions.body(id).filter(bot -> Bridge.safeSite(bot, job.target, done)).isPresent();
        if (step.action().equals("mine_iron")) {
            for (int i = done; i < job.target.positions().size(); i++)
                if (!job.target.valid(job.target.positions().get(i))) return false;
        }
        return true;
    }

    private String accept(TaskSlot slot, Ticket ticket, List<Step> steps) {
        return accept(slot, ticket, steps, Optional.empty());
    }

    private String accept(TaskSlot slot, Ticket ticket, List<Step> steps, Optional<ReturnTarget> captured) {
        var id = ticket.bot();
        boolean agent = captured.isPresent();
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
                    case "hold" -> {
                        if (!agent || !dev.minebot.survival.LawPolicy.order(step)) throw invalid();
                    }
                    case "return", "return_to_owner", "follow", "retreat", "deliver" -> {
                        if (step.action().equals("follow")) requireFollow(sessions.requireOwner(id).getUUID());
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
                job.balance(sessions.requireBody(id));
                if (!sessions.guard().allowHandoff(id, null)) throw handoff();
            }
            BlockPos rally = null;
            if (plan.stream().anyMatch(Step::returnsToOwner)) {
                var owner = sessions.requireOwner(id);
                var destination = captured.orElseGet(() -> ReturnTarget.capture(owner, sessions.canFollow(owner.getUUID())));
                if (destination.fixed()) rally = destination.landing().orElseThrow(() ->
                        new IllegalArgumentException("No safe ground near your position. Choose a clear landing."));
                else requireFollow(owner.getUUID());
            }
            if (!slot.accept(ticket, plan)) throw invalid();
            job.target = target;
            job.rally = rally;
            job.automatic = agent ? ticket.requestId() : null;
            String message = start(slot, ticket, job);
            // A return before mining starts a new trip too. Direct mining replaces drops only after its claim.
            if (plan.stream().skip(1).anyMatch(step -> step.action().equals("mine_iron"))
                    && (job.drops == null || !job.drops.sameOrder(ticket))) job.forgetDrops();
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
                var drops = job.drops != null && job.drops.sameOrder(t) ? job.drops : new MiningDrops(t);
                job.mining = new MineIron(sessions, job.movement, drops);
                if (!job.mining.claim(t, job.target, 0))
                    throw new IllegalArgumentException("The ore is already reserved.");
                // Rejected claims must not consume a previous order's verified pickup balance.
                job.drops = drops;
                yield "Mining up to " + job.target.positions().size() + " iron ore.";
            }
            case "deliver" -> {
                int count = job.balance(sessions.requireBody(id));
                if (!sessions.guard().allowHandoff(id, t)) throw handoff();
                slot.deliveryAmount(t, count);
                job.delivery = new Deliver(sessions, job.drops);
                yield "Preparing to toss " + Deliver.quantity(count) + ".";
            }
            case "bridge" -> {
                job.bridge = new Bridge(sessions, job.movement, job.target, () -> System.nanoTime() / 1_000_000);
                yield preview(id);
            }
            case "hold" -> {
                job.holdTicks = 20 * step.count();
                yield "Waiting for " + step.count() + "s.";
            }
            case "return", "return_to_owner", "retreat" -> {
                if (job.rally != null) yield "Returning to the safe spot where you gave the order.";
                requireFollow(sessions.requireOwner(id).getUUID());
                yield step.action().equals("retreat") ? "Retreating with you." : "Returning to you.";
            }
            case "follow" -> {
                requireFollow(sessions.requireOwner(id).getUUID());
                yield "Following you.";
            }
            default -> throw invalid();
        };
    }

    public String resume(BotId id) {
        var job = work.apply(id);
        if (job.mining != null) {
            var slot = sessions.requireTask(id);
            var ticket = slot.active().orElseThrow();
            if (!job.mining.claim(ticket, job.target, slot.outcome().completed())) {
                slot.finish(ticket, State.BLOCKED, "The ore is already reserved.");
                throw new IllegalArgumentException("The ore is already reserved.");
            }
        }
        return preview(id);
    }

    public String preview(BotId id) {
        var slot = sessions.requireTask(id);
        var job = work.apply(id);
        var bridge = job.bridge;
        if (bridge == null) return null;
        var bot = sessions.requireBody(id);
        var owner = sessions.requireOwner(id);
        var view = Observation.local(bot.position(), owner.position(), "", Set.of(), null);
        var preview = bridge.preview(slot.active().orElseThrow(), view, slot.plan().getFirst().count());
        if (preview == null) return "Paused for cobblestone.";
        if (preview.ticket().requestId().equals(job.automatic)) {
            if (!bridge.confirm(owner.getUUID(), preview.ticket())) throw invalid();
            return "Building the verified bridge.";
        }
        return preview.describe(sessions.registry().displayName(owner.getUUID(), id));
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
        if (job.drops != null) job.drops.verify(sessions.requireBody(id));
        var ticket = slot.active().orElse(null);
        if (job.phase == Phase.IDLE || ticket == null || slot.pause().isPresent()) return slot.outcome();
        // Mining can follow a return. Do not lose a transient obstruction while the first step runs.
        if (job.target != null && job.mining == null && slot.plan().stream().anyMatch(s -> s.action().equals("mine_iron"))
                && !sessions.guard().allowRemaining(ticket, job.target, 0)) return slot.outcome();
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
        var owner = sessions.requireOwner(id);
        switch (step.action()) {
            case "follow", "retreat", "return", "return_to_owner" -> {
                if (job.rally != null) {
                    var arrival = job.movement.walkTo(ticket, owner, job.rally);
                    if ((arrival.state() == State.BLOCKED || arrival.state() == State.DONE)
                            && slot.finish(ticket, arrival.state(), arrival.reason())) tell(id, arrival.reason());
                } else if (!sessions.canFollow(owner.getUUID())) {
                    slot.interrupt("owner left survival");
                } else job.movement.tick(ticket, owner,
                        step.action().equals("return") || step.action().equals("return_to_owner"));
            }
            case "hold" -> {
                if (--job.holdTicks <= 0) slot.finish(ticket, State.DONE, "wait complete");
            }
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
        sessions.owner(id).ifPresent(owner -> sessions.notifyOwner(id, owner, " · " + message));
    }
}
