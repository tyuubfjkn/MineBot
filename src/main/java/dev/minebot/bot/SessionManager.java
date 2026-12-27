package dev.minebot.bot;

import dev.minebot.MineBot;
import dev.minebot.bot.BotRegistry.Binding;
import dev.minebot.carpet.ActionDriver;
import dev.minebot.carpet.CarpetBody;
import dev.minebot.display.OverheadStatus;
import dev.minebot.metrics.RunStats;
import dev.minebot.model.ModelClient;
import dev.minebot.model.PendingRequests;
import dev.minebot.skill.Bridge;
import dev.minebot.skin.SkinCatalog;
import dev.minebot.skin.SkinService;
import dev.minebot.survival.Needs;
import dev.minebot.survival.Vitals;
import dev.minebot.task.Runner;
import dev.minebot.task.SupplyPause;
import dev.minebot.task.TaskSlot;
import dev.minebot.task.Ticket;
import dev.minebot.team.Reservations;
import dev.minebot.world.ActionGuard;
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
import net.minecraft.server.players.NameAndId;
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
        private final SkinCatalog catalog;
        private final ModelClient model;
        private final boolean local;
        private boolean bound;

        private Prepared(Path config, Path world, Path data, boolean local) throws IOException {
            this.world = world;
            this.local = local;
            identity = new BodyIdentity(world);
            profiles = ProfileStore.open(world);
            try {
                var key = world.getFileName().toString();
                registry = BotRegistry.load(config, key, profiles, identity);
                policy = local ? WorkPolicy.closed() : WorkPolicy.load(config.resolveSibling("policy.json"), key);
                Path skins = local ? data : config.resolveSibling("skins.json");
                catalog = skins == null ? SkinCatalog.empty() : SkinCatalog.load(skins);
                model = local ? ModelClient.disabled() : ModelClient.open(config.resolveSibling("policy.json"), data);
            } catch (IOException | RuntimeException ex) {
                profiles.close();
                throw ex;
            }
        }

        public SessionManager bind(MinecraftServer server, Executor io) {
            if (!server.isSameThread()) throw new IllegalStateException("Server thread required");
            if (bound || !world.equals(server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize()))
                throw new IllegalArgumentException("Wrong or already bound world");
            bound = true;
            identity.attach(server);
            profiles.beginTick();
            return new SessionManager(server, this, io);
        }

        @Override public void close() {
            model.close();
            profiles.close();
        }
    }

    /** IO worker only. Bind on the server thread when ready, or close off-thread if the server stopped first. */
    public static Prepared prepare(Path config, Path world) throws IOException {
        return prepare(config, world, world.toAbsolutePath().normalize().resolveSibling("minebot-data"));
    }

    public static Prepared prepare(Path config, Path world, Path data) throws IOException {
        return new Prepared(config, world.toAbsolutePath().normalize(), data, false);
    }

    public static Prepared prepareLocal(Path config, Path world) throws IOException {
        return prepareLocal(config, world, null);
    }

    public static Prepared prepareLocal(Path config, Path world, Path skins) throws IOException {
        Path root = world.toAbsolutePath().normalize();
        if (!config.toAbsolutePath().normalize().equals(root.resolve("minebot").resolve(LocalRegistration.FILE)))
            throw new IllegalArgumentException("Wrong local registration");
        return new Prepared(config, root, skins, true);
    }

    private final class Session {
        final Runner.Work work = new Runner.Work(SessionManager.this);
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
            task = new TaskSlot(binding.id(), this::release, reservations::release, stats());
        }

        void release() {
            work.release(task);
            notice = Needs.Notice.NONE;
            if (player != null) ActionDriver.release(player);
        }
    }

    private final MinecraftServer server;
    private final Prepared data;
    private final Executor io;
    private final Map<BotId, Session> sessions = new HashMap<>();
    private final Map<BotId, CompletableFuture<Void>> pending = new HashMap<>();
    private final Runner runner = new Runner(this, id -> sessions.get(id).work);
    private final PendingRequests requests;
    private final LocalModel<ServerPlayer> localModel;
    private long generation;
    private long tickStart;
    private boolean ticking;
    private final Reservations reservations = new Reservations(ticket -> {
        var slot = task(ticket.bot()).orElse(null);
        return slot != null && slot.isCurrent(ticket) ? body(ticket.bot()).orElseThrow().level().dimension() : null;
    });
    private final WorldWatch watch = new WorldWatch(this);
    private final WorkZone workZone;
    private final SkinService skins;
    private final ActionGuard guard = new ActionGuard(this);
    private final OverheadStatus overhead = new OverheadStatus(this);
    private boolean stopped;
    private final CompletableFuture<Void> closed = new CompletableFuture<>();

    private SessionManager(MinecraftServer server, Prepared data, Executor io) {
        this.server = server;
        this.data = data;
        this.localModel = data.local ? new LocalModel<>(data.model, this::currentHost,
                (player, text) -> player.sendSystemMessage(Component.literal(text)), this::cancelRequests) : null;
        this.requests = new PendingRequests(this, data.local);
        this.workZone = new WorkZone(this, data.policy, id -> {
            var session = sessions.get(id);
            if (session != null) session.task.revokeWork();
        });
        this.skins = new SkinService(data.profiles, data.catalog,
                id -> body(id).isPresent() ? sessions.get(id).task : null, this::receiptSession, server,
                server.services().profileRepository(), server.services().sessionService(),
                () -> System.nanoTime() / 1_000_000);
        this.io = io;
    }

    private void requireThread() {
        if (!server.isSameThread()) throw new IllegalStateException("Server thread required");
    }

    public BotRegistry registry() { requireThread(); return data.registry; }
    public ModelClient model() { requireThread(); return data.local ? localModel.client() : data.model; }
    public RunStats stats() { requireThread(); return data.model.stats(); }
    public long generation() { requireThread(); return generation; }
    public SkinService skins() { requireThread(); return skins; }
    public PendingRequests requests() { requireThread(); return requests; }
    public Runner runner() { requireThread(); return runner; }
    public Reservations reservations() { requireThread(); return reservations; }
    public WorldWatch watch() { requireThread(); return watch; }
    public WorkZone workZone() { requireThread(); return workZone; }
    public ActionGuard guard() { requireThread(); return guard; }

    private boolean currentHost(ServerPlayer player) {
        return data.local && !stopped && MineBot.localOwner(player) && player.level().getServer() == server
                && MineBot.sessions(server).orElse(null) == this;
    }

    private LocalModel<ServerPlayer> localModel(ServerPlayer owner) {
        requireThread();
        if (!currentHost(owner)) throw new IllegalArgumentException("Local host required.");
        return localModel;
    }

    public void enableModel(ServerPlayer owner, String endpoint, String model, String secret, int limit) {
        var local = localModel(owner);
        var id = owner.getUUID();
        local.enable(owner, CompletableFuture.supplyAsync(() -> ModelClient.local(id, endpoint, model, secret, limit), io));
    }

    public void disableModel(ServerPlayer owner) { localModel(owner).disable(); }
    public String modelStatus(ServerPlayer owner) { return localModel(owner).status(owner.getUUID()); }
    public void testModel(ServerPlayer owner) { localModel(owner).test(owner, owner.getUUID()); }

    // Administrative cleanup must reach tickets even after the old player has lost permission.
    private void cancelRequests() {
        for (var session : List.copyOf(sessions.values())) {
            var slot = session.task;
            slot.pending().ifPresent(slot::reject);
        }
    }

    public void retireHost() {
        requireThread();
        if (!data.local) return;
        generation++;
        workZone.revoke();
        localModel.disable();
    }

    /** Retire all old inputs, tickets, stock credits and admissions before accepting guests. */
    public void beforeLan() {
        requireThread();
        if (!data.local || stopped) return;
        retireHost();
        for (var session : List.copyOf(sessions.values())) {
            var id = session.binding.id();
            if (session.state != State.ONLINE || !session.attempt.owns(session.player) || !authorized(session)) {
                leave(id);
                continue;
            }
            watch.forget(id);
            session.work.forgetDrops();
            session.task = session.task.transition("opened to LAN");
            session.task.waitHere();
        }
    }

    /** The guest keeps the real account. Use the trusted removal path, never the now-conflicting selector. */
    public void visitor(NameAndId visitor) {
        requireThread();
        if (!data.local || stopped) return;
        data.identity.remember(visitor);
        for (var session : List.copyOf(sessions.values())) {
            var binding = session.binding;
            var name = data.registry.localRoster(binding.owner()).get(binding.id());
            if (name == null || !BodyIdentity.conflict(visitor, binding, name)) continue;
            leave(binding.id());
            if (currentHost(session.owner)) session.owner.sendSystemMessage(Component.literal(
                    name + " left because of a player identity conflict. For a nickname collision, "
                            + "rename the offline companion in MineBot and join again."));
        }
    }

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

    /** A later profile failure must not change the outcome of an already authorized commit. */
    private TaskSlot receiptSession(BotId id) {
        requireThread();
        var session = sessions.get(id);
        return session != null && session.state == State.ONLINE && ownerPresent(session)
                && session.attempt.owns(session.player) ? session.task : null;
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

    /** Only a currently placed body counts. Never infer ownership from a profile or UUID. */
    public boolean isOnlineBody(ServerPlayer player) {
        requireThread();
        for (var session : sessions.values()) {
            if (session.player == player && session.state == State.ONLINE) return session.attempt.owns(player);
        }
        return false;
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
            if (pause.cancellation() != null)
                throw new IllegalArgumentException(registry().displayName(owner, id) + " stopped because " + pause.cancellation());
            var gaps = pause.gaps();
            if (!gaps.isEmpty()) throw new IllegalArgumentException(Needs.describe(gaps));
            throw new IllegalArgumentException("The original task is no longer safe or valid.");
        }
        var session = sessions.get(id);
        session.notice = Needs.Notice.NONE;
        return runner.resume(id);
    }

    /** Releasing the cancelled order can change the session or disconnect the original recipient. */
    public Optional<String> pauseReceipt(Ticket ticket, TaskSlot origin, ServerPlayer recipient, String reason) {
        var id = ticket.bot();
        if (task(id).orElse(null) != origin || owner(id).orElse(null) != recipient) return Optional.empty();
        return Optional.of(registry().displayName(recipient.getUUID(), id) + " stopped because " + reason);
    }

    private void checkNeeds(Session session) {
        if (!session.player.isAlive() || session.restore.died()) return;
        var origin = session.task;
        var before = origin.pause();
        var pause = before.filter(SupplyPause::recheck);
        var gaps = pause.map(SupplyPause::gaps).orElse(Map.of());
        var id = session.binding.id();
        if (!authorized(session) || session.state != State.ONLINE || session.task != origin) return;
        before.filter(p -> p.cancellation() != null)
                .flatMap(p -> pauseReceipt(p.ticket(), origin, session.owner, p.cancellation()))
                .ifPresent(message -> session.owner.sendSystemMessage(Component.literal(message)));
        var all = Needs.observe(session.player, Vitals.read(session.player), gaps);
        var requests = session.needs.requests(all);
        boolean ready = pause.isPresent() && gaps.isEmpty();
        session.notice = Needs.notice(all, pause.isPresent(), ready);
        boolean notify = pause.isPresent() && pause.get().notifyReady(gaps, requests);
        if (requests.isEmpty() && !notify) return;
        String name = registry().displayName(session.binding.owner(), id);
        String prompt = notify ? "Ready. Use /ai " + name + " {resume}." : "";
        String message = (Needs.describe(requests) + " " + prompt).trim();
        session.owner.sendSystemMessage(Component.literal(name + " · " + message));
    }

    public void onTransition(ServerPlayer player, String reason) {
        requireThread();
        overhead.stopTracking(null, player);
        for (var session : List.copyOf(sessions.values())) {
            if (session.state == State.LEAVING || session.owner != player && session.player != player) continue;
            if (data.local && session.owner == player) {
                leave(session.binding.id());
                continue;
            }
            if (session.player == player) overhead.remove(session.binding.id());
            watch.forget(session.binding.id());
            session.work.forgetDrops();
            session.task = session.task.transition(reason);
        }
    }

    private boolean ownerPresent(Session session) {
        return !stopped && server.getPlayerList().getPlayer(session.binding.owner()) == session.owner
                && !session.owner.hasDisconnected() && !session.owner.isRemoved()
                && (!data.local || MineBot.localOwner(session.owner));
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
        session.attempt.spawn(id, skins).whenCompleteAsync((body, error) -> {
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
            if (notify) session.owner.sendSystemMessage(Component.literal(data.local
                    ? "Companion could not join. Try open ground or clear the last logout area. Check the world backup if it persists."
                    : "Companion could not join. Check the camp, identity and saved data."));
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

    public void endTick() {
        updateDisplays();
        // Activation can occur part-way through a tick.
        if (ticking) stats().record(System.nanoTime() - tickStart);
        ticking = false;
    }

    public void tick() {
        requireThread();
        tickStart = System.nanoTime();
        ticking = true;
        data.profiles.beginTick();
        workZone.tick();
        if (data.local) localModel.tick();
        var stats = stats();
        int searches = 0;
        reservations.beginTick();
        // Stable precedence for two bodies entering the same unoccupied passage this tick.
        var ordered = sessions.values().stream().sorted(Comparator.comparing(s -> s.binding.id().value())).toList();
        for (Session session : ordered) {
            BotId id = session.binding.id();
            if (session.state == State.LEAVING && session.player != null && !session.attempt.present())
                finish(session);
            else if (!authorized(session) || session.state == State.ONLINE && !session.attempt.owns(session.player))
                leave(id);
            else if (session.state == State.ONLINE) {
                guard.tick(id);
                if (session.state == State.ONLINE) {
                    long start = System.nanoTime();
                    runner.tick(id);
                    stats.runner(System.nanoTime() - start);
                    if (session.work.searching()) searches++;
                }
                if (session.state == State.ONLINE) checkNeeds(session);
            }
        }
        requests.tick();
        stats.backlog(searches);
    }

    public void stop() {
        stopAsync();
    }

    /** The returned stage settles only after logout verification, profile writes and unlock. */
    public CompletableFuture<Void> stopAsync() {
        requireThread();
        if (stopped) return closed;
        retireHost();
        stopped = true;
        skins.close();
        data.model.close();
        for (Session session : List.copyOf(sessions.values())) {
            // A crash also calls stopServer, but without halt() clearing the running flag.
            if (server.isStopped() && server.isRunning()) {
                finish(session);
                continue;
            }
            leave(session.binding.id());
            // Placement may have completed just before shutdown, with the admission callback still queued.
            if (data.local && session.player == null && session.attempt.present()) session.attempt.disconnect();
            finish(session);
        }
        var drained = CompletableFuture.allOf(pending.values().toArray(CompletableFuture[]::new));
        Thread.ofPlatform().daemon(false).name("minebot-profile-close").start(() -> {
            // Each failed settlement already reports its own cause. Still drain every claim before unlocking.
            try {
                var verification = drained.handle((ignored, failure) -> failure).join();
                data.close();
                if (verification == null) closed.complete(null);
                else closed.completeExceptionally(verification);
            } catch (RuntimeException failure) {
                closed.completeExceptionally(failure);
                if (!data.profiles.reportedWriteFailure(failure))
                    LoggerFactory.getLogger(SessionManager.class).error("Could not close MineBot profiles");
            }
        });
        return closed;
    }
}
