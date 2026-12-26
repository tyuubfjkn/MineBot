package dev.minebot.bot;

import dev.minebot.bot.BotRegistry.Binding;
import dev.minebot.carpet.ActionDriver;
import dev.minebot.carpet.CarpetBody;
import dev.minebot.display.OverheadStatus;
import dev.minebot.nav.FollowTask;
import dev.minebot.skill.Bridge;
import dev.minebot.skill.Deliver;
import dev.minebot.skill.MineIron;
import dev.minebot.skill.MiningDrops;
import dev.minebot.survival.Needs;
import dev.minebot.survival.Vitals;
import dev.minebot.task.SupplyPause;
import dev.minebot.task.Step;
import dev.minebot.task.TaskSlot;
import dev.minebot.task.Ticket;
import dev.minebot.world.ActionGuard;
import dev.minebot.world.Observation;
import dev.minebot.world.TargetLock;
import dev.minebot.world.WorkPolicy;
import dev.minebot.world.WorkZone;
import dev.minebot.world.WorldWatch;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.LoggerFactory;

/** One world, one server thread. A Session object is the unrepeatable token for one join. */
public final class SessionManager {
    public enum State { OFFLINE, JOINING, ONLINE, LEAVING }

    public static final class Prepared implements AutoCloseable {
        private final Path world;
        private final ProfileStore profiles;
        private final BodyIdentity identity;
        private final BotRegistry registry;
        private final WorkPolicy policy;
        private boolean bound;

        private Prepared(Path config, Path world) throws IOException {
            this.world = world;
            identity = new BodyIdentity(world);
            profiles = ProfileStore.open(world);
            try {
                var key = world.getFileName().toString();
                registry = BotRegistry.load(config, key, profiles, identity);
                policy = WorkPolicy.load(config.resolveSibling("policy.json"), key);
            } catch (IOException | RuntimeException ex) {
                close();
                throw ex;
            }
        }

        public SessionManager bind(MinecraftServer server, Executor io) {
            if (!server.isSameThread()) throw new IllegalStateException("Server thread required");
            if (bound || !world.equals(server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize()))
                throw new IllegalArgumentException("Wrong or already bound world");
            bound = true;
            identity.attach(server);
            return new SessionManager(server, this, io);
        }

        @Override public void close() { profiles.close(); }
    }

    /** IO worker only. Bind on the server thread when ready, or close off-thread if the server stopped first. */
    public static Prepared prepare(Path config, Path world) throws IOException {
        return new Prepared(config, world.toAbsolutePath().normalize());
    }

    private final class Session {
        final FollowTask movement = new FollowTask(SessionManager.this);
        MineIron mining;
        Bridge bridge;
        MiningDrops drops;
        Deliver delivery;
        TargetLock iron;
        final Binding binding;
        final ServerPlayer owner;
        final Needs needs = new Needs(() -> System.nanoTime() / 1_000_000);
        Needs.Notice notice = Needs.Notice.NONE;
        State state = State.JOINING;
        SurvivalRestore restore;
        CarpetBody attempt;
        ServerPlayer player;
        TaskSlot task;

        Session(Binding binding, ServerPlayer owner) {
            this.binding = binding;
            this.owner = owner;
            task = new TaskSlot(binding.id(), this::release);
        }

        void release() {
            movement.clear();
            delivery = null;
            if (task.active().isEmpty()) bridge = null;
            if (task.pause().isEmpty()) {
                mining = null;
                iron = null;
            }
            notice = Needs.Notice.NONE;
            if (player != null) ActionDriver.release(player);
        }
    }

    private final MinecraftServer server;
    private final Prepared data;
    private final Executor io;
    private final Map<BotId, Session> sessions = new HashMap<>();
    private final Map<BotId, CompletableFuture<Void>> pending = new HashMap<>();
    private final WorldWatch watch = new WorldWatch(this);
    private final WorkZone workZone;
    private final ActionGuard guard = new ActionGuard(this);
    private final OverheadStatus overhead = new OverheadStatus(this);
    private boolean stopped;

    private SessionManager(MinecraftServer server, Prepared data, Executor io) {
        this.server = server;
        this.data = data;
        this.workZone = new WorkZone(this, data.policy);
        this.io = io;
    }

    private void requireThread() {
        if (!server.isSameThread()) throw new IllegalStateException("Server thread required");
    }

    public BotRegistry registry() { requireThread(); return data.registry; }
    public WorldWatch watch() { requireThread(); return watch; }
    public WorkZone workZone() { requireThread(); return workZone; }
    public ActionGuard guard() { requireThread(); return guard; }

    public State state(BotId id) {
        requireThread();
        var session = sessions.get(id);
        return session == null ? State.OFFLINE : session.state;
    }

    public Optional<ServerPlayer> body(BotId id) {
        requireThread();
        var session = sessions.get(id);
        return session != null && session.state == State.ONLINE && session.attempt.owns(session.player)
                && authorized(session) ? Optional.of(session.player) : Optional.empty();
    }

    /** Resolve afresh on the server thread before applying a worker result. */
    public Optional<TaskSlot> task(BotId id) {
        return body(id).map(player -> sessions.get(id).task);
    }

    public Optional<ServerPlayer> owner(BotId id) {
        return body(id).map(player -> sessions.get(id).owner);
    }

    public Needs.Notice notice(BotId id) {
        requireThread();
        var session = sessions.get(id);
        return session == null ? Needs.Notice.NONE : session.notice;
    }

    public void onDamage(ServerPlayer player) {
        requireThread();
        for (var session : List.copyOf(sessions.values())) {
            var id = session.binding.id();
            if (body(id).isPresent()) guard.damage(id, player);
        }
    }

    public void stop(UUID owner, BotId id) {
        registry().binding(owner, id);
        var session = sessions.get(id);
        if (session != null) session.task.stop();
    }

    public void waitHere(UUID owner, BotId id) {
        registry().binding(owner, id);
        var session = sessions.get(id);
        if (session != null) session.task.waitHere();
    }

    public void navigate(UUID owner, BotId id, String verb) {
        registry().binding(owner, id);
        var slot = task(id).orElseThrow(() -> new IllegalArgumentException("Companion is offline."));
        if (!Set.of("follow", "retreat", "return").contains(verb) || !guard.safeToResume(id))
            throw new IllegalArgumentException("We cannot move safely together here.");
        var ticket = slot.begin(UUID.randomUUID());
        if (!slot.accept(ticket, List.of(new Step(verb, "owner", 0))))
            throw new IllegalArgumentException("Movement cancelled.");
    }

    public String mine(UUID owner, BotId id, int limit) {
        registry().binding(owner, id);
        var slot = task(id).orElseThrow(() -> new IllegalArgumentException("Companion is offline."));
        if (limit < 1 || limit > 8 || !guard.safeToResume(id))
            throw new IllegalArgumentException("We cannot mine safely here.");
        var session = sessions.get(id);
        var ticket = slot.begin(UUID.randomUUID());
        var target = watch.lockIron(session.owner, ticket, limit).orElse(null);
        if (target == null || !slot.accept(ticket, List.of(new Step("mine_iron", "pointed", limit)))) {
            slot.reject(ticket);
            throw new IllegalArgumentException("Point at visible iron ore within the permitted work area.");
        }
        session.iron = target;
        session.drops = new MiningDrops(ticket);
        session.mining = new MineIron(this, session.movement, session.drops);
        return "Mining up to " + target.positions().size() + " iron ore.";
    }

    public String deliver(UUID owner, BotId id) {
        registry().binding(owner, id);
        var slot = task(id).orElseThrow(() -> new IllegalArgumentException("Companion is offline."));
        var session = sessions.get(id);
        int count = session.drops == null ? 0 : session.drops.deliverable(session.player);
        if (count == 0) throw new IllegalArgumentException("No verified mining drops to deliver.");
        if (!guard.allowHandoff(id, null))
            throw new IllegalArgumentException("Come within 3.5 blocks and clear the way for a safe handoff.");
        var ticket = slot.begin(UUID.randomUUID());
        if (!slot.accept(ticket, List.of(new Step("deliver", "owner", count))))
            throw new IllegalArgumentException("Delivery cancelled.");
        session.delivery = new Deliver(this, session.drops);
        return "Preparing to toss " + Deliver.quantity(count) + ".";
    }

    public String bridge(UUID owner, BotId id, int length) {
        registry().binding(owner, id);
        var slot = task(id).orElseThrow(() -> new IllegalArgumentException("Companion is offline."));
        var session = sessions.get(id);
        var ticket = slot.begin(UUID.randomUUID());
        var target = guard.safeToResume(id) ? watch.lockBridge(session.owner, ticket, length).orElse(null) : null;
        if (target == null || !slot.accept(ticket, List.of(new Step("bridge", "pointed", length)))) {
            slot.reject(ticket);
            throw new IllegalArgumentException("Point at a safe edge inside the permitted work area.");
        }
        session.bridge = new Bridge(this, session.movement, target, () -> System.nanoTime() / 1_000_000);
        return preview(session);
    }

    private String preview(Session session) {
        var slot = session.task;
        var view = Observation.local(session.player.position(), session.owner.position(), "", Set.of(), null);
        var preview = session.bridge.preview(slot.active().orElseThrow(), view, slot.plan().getFirst().count());
        return preview == null ? "Paused for cobblestone."
                : preview.describe(registry().displayName(session.binding.owner(), session.binding.id()));
    }

    public String confirm(UUID owner, BotId id) {
        registry().binding(owner, id);
        var ticket = task(id).flatMap(TaskSlot::active).orElse(null);
        var session = sessions.get(id);
        if (ticket == null || session.bridge == null || !session.bridge.confirm(owner, ticket))
            throw new IllegalArgumentException("No valid bridge preview. Check the site and supplies.");
        return "Bridge confirmed.";
    }

    private void move(Session session) {
        var slot = session.task;
        var ticket = slot.active().orElse(null);
        if (ticket != null && session.bridge != null && slot.pause().isEmpty()) {
            session.bridge.tick(ticket);
            return;
        }
        if (ticket == null || !slot.isCurrent(ticket)) return;
        switch (slot.plan().getFirst().action()) {
            case "follow", "retreat" -> session.movement.tick(ticket, session.owner, false);
            case "return", "return_to_owner" -> session.movement.tick(ticket, session.owner, true);
            case "deliver" -> {
                if (session.delivery != null) session.delivery.tick(ticket, session.owner);
            }
            case "mine_iron" -> {
                if (session.mining != null)
                    session.mining.tick(ticket, session.iron, slot.plan().getFirst().count());
            }
        }
    }

    /** Skills pin target and progress checks to their original authorization. Only delivery reads earned stock. */
    public boolean pauseForSupplies(Ticket ticket, int completed, BooleanSupplier targetValid, IntSupplier earned) {
        var id = ticket.bot();
        var slot = task(id).orElse(null);
        if (slot == null || !slot.isCurrent(ticket)) return false;
        var session = sessions.get(id);
        var bot = session.player;
        var action = slot.plan().getFirst().action();
        return slot.pauseForSupplies(ticket, session.binding.owner(), completed, left -> switch (action) {
            case "bridge" -> Needs.bridge(left, Bridge.stock(bot));
            case "mine_iron" -> Needs.mining(bot);
            case "deliver" -> Needs.delivery(left, Math.min(earned.getAsInt(),
                    bot.getInventory().countItem(Items.RAW_IRON)));
            default -> Map.of();
        }, () -> guard.safeToResume(id) && targetValid.getAsBoolean());
    }

    public String resume(UUID owner, BotId id) {
        registry().binding(owner, id);
        var pause = task(id).flatMap(TaskSlot::pause).orElseThrow(() ->
                new IllegalArgumentException("No task is paused for supplies."));
        if (!pause.resume(owner, pause.ticket())) {
            var gaps = pause.gaps();
            if (!gaps.isEmpty()) throw new IllegalArgumentException(Needs.describe(gaps));
            throw new IllegalArgumentException("The original task is no longer safe or valid.");
        }
        var session = sessions.get(id);
        session.notice = Needs.Notice.NONE;
        return session.bridge == null ? null : preview(session);
    }

    private void checkNeeds(Session session) {
        if (!session.player.isAlive() || session.restore.died()) return;
        var pause = session.task.pause().filter(SupplyPause::recheck);
        var gaps = pause.map(SupplyPause::gaps).orElse(Map.of());
        var id = session.binding.id();
        if (!authorized(session) || session.state != State.ONLINE) return;
        var all = Needs.observe(session.player, Vitals.read(session.player), gaps);
        String requests = session.needs.requests(all);
        boolean ready = pause.isPresent() && gaps.isEmpty();
        session.notice = Needs.notice(all, pause.isPresent(), ready);
        boolean notify = ready && pause.get().notifyReady();
        if (requests.isEmpty() && !notify) return;
        String name = registry().displayName(session.binding.owner(), id);
        String prompt = notify ? "Ready. Use /ai " + name + " {resume}." : "";
        session.owner.sendSystemMessage(Component.literal(name + " · " + (requests + " " + prompt).trim()));
    }

    public void onTransition(ServerPlayer player, String reason) {
        requireThread();
        overhead.stopTracking(null, player);
        for (var session : List.copyOf(sessions.values())) {
            if (session.state == State.LEAVING || session.owner != player && session.player != player) continue;
            if (session.player == player) overhead.remove(session.binding.id());
            watch.forget(session.binding.id());
            session.drops = null;
            session.task = session.task.transition(reason);
        }
    }

    private boolean ownerPresent(Session session) {
        return !stopped && server.getPlayerList().getPlayer(session.binding.owner()) == session.owner
                && !session.owner.hasDisconnected() && !session.owner.isRemoved();
    }

    private boolean authorized(Session session) {
        var b = session.binding;
        if (sessions.get(b.id()) != session || !ownerPresent(session)) return false;
        try {
            return data.registry.binding(b.owner(), b.id()).equals(b);
        } catch (IllegalArgumentException unavailable) {
            return false;
        }
    }

    public void join(UUID owner, BotId id) {
        requireThread();
        var binding = data.registry.binding(owner, id);
        var player = server.getPlayerList().getPlayer(owner);
        var session = new Session(binding, player);
        if (player == null || CarpetBody.fake(player) || !ownerPresent(session))
            throw new IllegalArgumentException("Owner unavailable");
        if (sessions.putIfAbsent(id, session) != null) return;
        session.restore = new SurvivalRestore(data.world, binding,
                pending.getOrDefault(id, CompletableFuture.completedFuture(null)), io);
        session.attempt = new CarpetBody(server, binding, session.restore,
                () -> session.state == State.JOINING && authorized(session));
        session.attempt.spawn(id).whenCompleteAsync((body, error) -> {
            if (error == null && session.state == State.JOINING && session.attempt.owns(body) && authorized(session)) {
                session.player = body;
                session.release();
                session.state = State.ONLINE;
                return;
            }
            boolean notify = session.state == State.JOINING && ownerPresent(session);
            session.state = State.LEAVING;
            session.attempt.disconnect();
            finish(session);
            if (notify) session.owner.sendSystemMessage(Component.literal(
                    "Companion could not join. Check the camp, identity and saved data."));
        }, server);
    }

    /** Use this overload for player requests. */
    public void leave(UUID owner, BotId id) {
        registry().binding(owner, id);
        leave(id);
    }

    /** Trusted lifecycle cleanup must still work if authorization has already been revoked. */
    public void leave(BotId id) {
        requireThread();
        Session session = sessions.get(id);
        if (session == null || session.state == State.LEAVING) return;
        session.state = State.LEAVING;
        overhead.remove(id);
        session.task.close();
        // An outstanding admission owns its own cleanup, including reentrant cancellation during placement.
        if (session.player == null) return;
        session.attempt.disconnect();
        finish(session);
    }

    private void finish(Session session) {
        session.task.close();
        var id = session.binding.id();
        if (sessions.remove(id, session)) {
            overhead.remove(id);
            watch.forget(id);
            pending.put(id, session.restore.finish());
        }
    }

    public void onLeave(ServerPlayer player) {
        requireThread();
        overhead.stopTracking(null, player);
        if (!CarpetBody.fake(player)) data.identity.remember(player.nameAndId());
        for (Session session : List.copyOf(sessions.values())) {
            if (session.owner == player) leave(session.binding.id());
            if (session.player == player) {
                overhead.remove(session.binding.id());
                session.state = State.LEAVING;
                session.task.close();
            }
        }
    }

    public void onStopTracking(ServerPlayer body, ServerPlayer viewer) {
        requireThread();
        overhead.stopTracking(body, viewer);
    }

    public void updateDisplays() {
        requireThread();
        for (Session session : sessions.values())
            if (session.state == State.ONLINE && !session.restore.died())
                overhead.tick(session.binding.id(), session.player, session.task);
    }

    public void tick() {
        requireThread();
        for (Session session : List.copyOf(sessions.values())) {
            BotId id = session.binding.id();
            if (session.state == State.LEAVING && session.player != null && !session.attempt.present())
                finish(session);
            else if (!authorized(session) || session.state == State.ONLINE && !session.attempt.owns(session.player))
                leave(id);
            else if (session.state == State.ONLINE) {
                if (session.drops != null) session.drops.verify(session.player);
                guard.tick(id);
                if (session.state == State.ONLINE) move(session);
                if (session.state == State.ONLINE) checkNeeds(session);
            }
        }
    }

    public void stop() {
        requireThread();
        if (stopped) return;
        stopped = true;
        for (Session session : List.copyOf(sessions.values())) {
            // A crash also calls stopServer, but without halt() clearing the running flag.
            if (server.isStopped() && server.isRunning()) finish(session);
            leave(session.binding.id());
            finish(session);
        }
        var drained = CompletableFuture.allOf(pending.values().toArray(CompletableFuture[]::new));
        Thread.ofPlatform().daemon(false).name("minebot-profile-close").start(() -> {
            try {
                try {
                    drained.join();
                } finally {
                    data.close();
                }
            } catch (RuntimeException failure) {
                LoggerFactory.getLogger(SessionManager.class).error("Could not close MineBot profiles");
            }
        });
    }
}
