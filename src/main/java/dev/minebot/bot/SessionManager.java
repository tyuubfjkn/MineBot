package dev.minebot.bot;

import dev.minebot.MineBot;
import dev.minebot.command.CommandAccess;
import dev.minebot.model.Budget;
import dev.minebot.model.WorldSummary.Event;
import dev.minebot.task.AgentRun;
import dev.minebot.task.WorldActions;
import java.util.concurrent.CompletionStage;
import dev.minebot.bot.BotRegistry.Binding;
import dev.minebot.carpet.ActionDriver;
import dev.minebot.carpet.CarpetBody;
import dev.minebot.display.OverheadStatus;
import dev.minebot.display.StatusText;
import dev.minebot.metrics.RunStats;
import dev.minebot.model.ModelClient;
import dev.minebot.model.PendingRequests;
import dev.minebot.skill.Bridge;
import dev.minebot.skin.SkinCatalog;
import dev.minebot.skin.SkinAuth;
import dev.minebot.skin.SkinService;
import dev.minebot.survival.Needs;
import dev.minebot.survival.Vitals;
import dev.minebot.task.Runner;
import dev.minebot.task.Step;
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
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.LoggerFactory;

/** One world, one server thread. A Session object is the unrepeatable token for one join. */
public final class SessionManager {
    public enum State { OFFLINE, JOINING, ONLINE, LEAVING }
    enum OwnerState { ACTIVE, DEAD, REPLACED }

    public static final class Prepared implements AutoCloseable {
        private final Path world;
        private final ProfileStore profiles;
        private final ContextStore contexts;
        private final BodyIdentity identity;
        private final BotRegistry registry;
        private final RespawnCoordinator.Snapshot deaths;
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
                deaths = RespawnCoordinator.scan(world, registry.registrations());
                policy = local ? WorkPolicy.closed() : WorkPolicy.load(config.resolveSibling("policy.json"), key);
                Path skins = local ? data : config.resolveSibling("skins.json");
                catalog = skins == null ? SkinCatalog.empty() : SkinCatalog.load(skins);
                model = local ? ModelClient.disabled() : ModelClient.open(config.resolveSibling("policy.json"), data);
                try {
                    contexts = ContextStore.open(world, local);
                } catch (RuntimeException ex) {
                    model.close();
                    throw ex;
                }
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
            try {
                model.close();
            } finally {
                try {
                    contexts.close();
                } finally {
                    profiles.close();
                }
            }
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
        final ServerGamePacketListenerImpl connection;
        ServerPlayer owner;
        OwnerState ownerState = OwnerState.ACTIVE;
        boolean reportedSeparation;
        boolean reportedDeath;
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
            this.connection = owner.connection;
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
    private final RespawnCoordinator respawns;
    private final Budget sessionBudget = new Budget(100);
    private final AgentRun agents;
    private final WorldActions actions;
    private final AdmissionQueue admissions = new AdmissionQueue();
    private record Creation(UUID token, String name) {}
    private final Map<UUID, Creation> creations = new HashMap<>();
    private final Set<UUID> announced = new HashSet<>();
    private final LocalModel<ServerPlayer> localModel;
    private long generation;
    private long tickStart;
    private boolean ticking;
    private final Reservations reservations = new Reservations(ticket -> {
        var slot = task(ticket.bot()).orElse(null);
        return slot != null && slot.isCurrent(ticket)
                ? body(ticket.bot()).map(player -> player.level().dimension()).orElse(null) : null;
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
        this.localModel = data.local ? new LocalModel<>(data.model, this::currentHost, this::retainedHost,
                (player, text) -> player.sendSystemMessage(Component.literal(text)), this::cancelRequests) : null;
        this.requests = new PendingRequests(this, data.local);
        this.actions = new WorldActions(this);
        this.agents = new AgentRun(actions, this::model, stats(), data.contexts);
        this.respawns = new RespawnCoordinator(server, data.world, data.deaths, io, pending, this::isUsable,
                (owner, id) -> admit(owner, id, true), id -> !sessions.containsKey(id),
                b -> data.registry.currentName(b.owner(), b.id()));
        for (var b : data.deaths.deaths().keySet())
            if (data.registry.frozen(b.owner(), b.id())) respawns.cancel(b.id());
        this.workZone = new WorkZone(this, data.policy, id -> {
            var session = sessions.get(id);
            actions.revokeWork(id);
            if (session != null) session.task.revokeWork();
        });
        this.skins = new SkinService(data.profiles, data.catalog,
                id -> body(id).isPresent() ? sessions.get(id).task : null, this::receiptSession, server,
                SkinAuth.from(server.services()),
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

    public void tell(UUID owner, String message) {
        requireThread();
        var player = server.getPlayerList().getPlayer(owner);
        if (!stopped && player != null && CommandAccess.eligible(player))
            player.sendSystemMessage(Component.literal(message));
    }

    public boolean local() { return data.local; }
    public boolean creating(UUID owner) { requireThread(); return creations.containsKey(owner); }
    public void effect(Ticket ticket, net.minecraft.core.BlockPos pos, boolean bridge) {
        requireThread();
        actions.changed(ticket, pos, bridge);
    }
    public AgentRun agents() { requireThread(); return agents; }
    public int modelLimit() { requireThread(); return sessionBudget.limit(); }
    public void modelLimit(ServerPlayer player, int limit) {
        localModel(player);
        sessionBudget.limit(limit);
    }

    public Optional<String> inactiveReason(UUID owner, BotId id) {
        if (registry().frozen(owner, id)) return Optional.of("frozen or quarantined");
        if (admissions.contains(id)) return Optional.of("queued");
        if (state(id) == State.ONLINE && body(id).isPresent()) return Optional.empty();
        return respawns.status(id);
    }

    public void checkJoin(UUID owner, BotId id) {
        requireThread();
        var binding = registry().binding(owner, id);
        if (!isUsable(binding)) throw new IllegalArgumentException("Companion frozen. Check /minebot bot status.");
        respawns.requireAvailable(id);
    }

    public void queueJoin(UUID owner, BotId id) {
        checkJoin(owner, id);
        if (!sessions.containsKey(id) && !respawns.request(registry().binding(owner, id))) admissions.offer(owner, id);
    }

    public void cancelAdmissions(UUID owner) {
        requireThread();
        admissions.cancel(owner);
        respawns.cancelRequests(owner);
        cancelRegistration(owner);
    }

    public String registering(UUID owner) {
        requireThread();
        var pending = creations.get(owner);
        return pending == null ? null : pending.name();
    }

    public void cancelRegistration(UUID owner) {
        requireThread();
        creations.remove(owner);
        data.registry.cancelCreation(owner);
    }

    /** The durable membership change and the following optional login have separate lifetimes. */
    public String create(ServerPlayer player, String name) {
        requireThread();
        UUID owner = player.getUUID();
        if (!registry().canCreate(owner)) throw new IllegalArgumentException("Creation is disabled for this player.");
        if (registry().roster(owner).size() >= registry().limit(owner))
            throw new IllegalArgumentException("No slots left. Check /minebot bot status.");
        if (creations.containsKey(owner)) throw new IllegalArgumentException("A registration is already pending.");
        var token = new Creation(UUID.randomUUID(), name);
        var saved = registry().create(owner, name);
        creations.put(owner, token);
        saved.whenCompleteAsync((id, error) -> {
            if (stopped || !creations.remove(owner, token) || !CommandAccess.eligible(player)) return;
            if (error != null) {
                player.sendSystemMessage(Component.literal("Registration failed. Check the name, permission and slots."));
                return;
            }
            try {
                queueJoin(owner, id);
                player.sendSystemMessage(Component.literal(name + " registered and queued to join."));
            } catch (IllegalArgumentException refused) {
                player.sendSystemMessage(Component.literal(name + " registered. Check /minebot bot status and use /minebot bot join " + name));
            }
        }, server);
        return "Registering " + name + "…";
    }

    private boolean isUsable(Binding b) {
        if (data.registry.frozen(b.owner(), b.id())) return false;
        try {
            return data.registry.binding(b.owner(), b.id()).equals(b);
        } catch (IllegalArgumentException unavailable) {
            return false;
        }
    }

    /** Invalidate outstanding tickets and logins synchronously, before any further game input. */
    public CompletionStage<Void> changeLimit(UUID owner, Integer value) {
        requireThread();
        var saved = value == null ? registry().resetLimit(owner) : registry().setLimit(owner, value);
        creations.remove(owner);
        int allowed = value == null ? 1 : value;
        var roster = registry().roster(owner);
        for (int index = allowed; index < roster.size(); index++) {
            var id = roster.get(index);
            admissions.remove(id);
            respawns.cancel(id);
            workZone.remove(id);
            agents.cancel(id);
            leave(id);
        }
        if (allowed < roster.size()) reportFreeze(saved, server, roster.size() - allowed, text -> tell(owner, text));
        return saved;
    }

    static void reportFreeze(CompletionStage<Void> saved, Executor server, int count, Consumer<String> notify) {
        saved.whenCompleteAsync((ignored, failure) -> notify.accept(failure == null
                ? count + (count == 1 ? " companion frozen." : " companions frozen.")
                        + " Registrations and inventories are retained."
                : "Registration limit unchanged. Stopped companions stay offline. Use /minebot bot join <name> to bring them back."),
                server);
    }

    private void announceFrozen(ServerPlayer player) {
        if (CarpetBody.fake(player) || !CommandAccess.eligible(player)) return;
        var owner = player.getUUID();
        if (!announced.add(owner)) return;
        int frozen = registry().roster(owner).size() - registry().limit(owner);
        if (frozen > 0) player.sendSystemMessage(Component.literal(frozen + " companions frozen. "
                + (data.local ? "Raise your registration limit with /minebot admin limit " + player.nameAndId().name() + " <number> and join them again."
                : "Ask the server administrator to raise your registration limit.")));
    }

    private void tryJoin(UUID owner, BotId id) {
        try {
            join(owner, id);
        } catch (IllegalArgumentException refused) {
            var player = server.getPlayerList().getPlayer(owner);
            if (player != null && CommandAccess.eligible(player)) player.sendSystemMessage(Component.literal(
                    "Could not join a companion. Check /minebot bot status."));
        }
    }

    public void onDeath(ServerPlayer player) {
        requireThread();
        respawns.onDeath(player);
        // The death hook has already revoked body(id). Use the exact dying restore,
        // before Carpet resets its health and queues the old connection's removal.
        var restore = SurvivalRestore.dying(player);
        if (restore == null) return;
        var id = restore.binding().id();
        var session = sessions.get(id);
        if (session == null || session.restore != restore || session.player != player
                || session.reportedDeath || session.state != State.ONLINE
                || !session.attempt.owns(player) || !authorized(session)) return;
        session.reportedDeath = true;
        var dead = new Vitals(0, player.getMaxHealth(), player.getFoodData().getFoodLevel());
        registry().currentName(session.binding.owner(), id).ifPresent(name ->
                session.owner.sendSystemMessage(Component.literal(name + " died. " + StatusText.health(dead) + ".")));
    }

    private boolean currentHost(ServerPlayer player) {
        return player != null && !player.isRemoved() && player.isAlive() && retainedHost(player);
    }

    private boolean retainedHost(ServerPlayer player) {
        return data.local && !stopped && MineBot.localPresent(player) && player.level().getServer() == server
                && MineBot.sessions(server).orElse(null) == this;
    }

    private LocalModel<ServerPlayer> localModel(ServerPlayer owner) {
        requireThread();
        if (!currentHost(owner)) throw new IllegalArgumentException("Local host required.");
        return localModel;
    }

    public void enableModel(ServerPlayer owner, String endpoint, String model, String secret, int limit,
                            ModelClient.Settings reuse) {
        localModel(owner).configure(owner, owner.getUUID(), endpoint, model, secret, limit, reuse, sessionBudget, io);
    }

    public ModelClient.Settings modelSettings(ServerPlayer owner) {
        return localModel(owner).settings(owner, owner.getUUID(), sessionBudget);
    }

    /** Additional restriction on motion, never a substitute for the caller's ownership checks. */
    public boolean canFollow(UUID owner) {
        requireThread();
        var player = server.getPlayerList().getPlayer(owner);
        return player != null && player.isAlive() && !player.isRemoved()
                && player.gameMode() == GameType.SURVIVAL;
    }

    public void disableModel(ServerPlayer owner) { localModel(owner).disable(); }
    public String modelStatus(ServerPlayer owner) {
        return localModel(owner).status(owner.getUUID()) + " · Used " + sessionBudget.used() + " / "
                + sessionBudget.limit() + " · Remaining " + sessionBudget.remaining() + " · Interval " + agents.interval() + "s";
    }
    public void testModel(ServerPlayer owner) { localModel(owner).test(owner, owner.getUUID()); }

    // Administrative cleanup must reach tickets even after the old player has lost permission.
    private void cancelRequests(ModelClient previous, ModelClient next) {
        agents.providerChanged(previous, next);
        for (var session : List.copyOf(sessions.values())) {
            var slot = session.task;
            slot.pending().ifPresent(slot::reject);
        }
    }

    public void retireHost() {
        requireThread();
        if (!data.local) return;
        generation++;
        for (UUID owner : List.copyOf(creations.keySet())) cancelAdmissions(owner);
        if (server.getSingleplayerProfile() != null) cancelAdmissions(new NameAndId(server.getSingleplayerProfile()).id());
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
        return session != null && session.state == State.ONLINE && !session.restore.died()
                && session.attempt.owns(session.player) && authorized(session) ? Optional.of(session.player) : Optional.empty();
    }

    /** A later profile failure must not change the outcome of an already authorized commit. */
    private TaskSlot receiptSession(BotId id) {
        requireThread();
        var session = sessions.get(id);
        return session != null && session.state == State.ONLINE && !session.restore.died() && ownerPresent(session)
                && session.attempt.owns(session.player) ? session.task : null;
    }

    /** Resolve afresh on the server thread before applying a worker result. */
    public Optional<TaskSlot> task(BotId id) {
        return body(id).map(player -> sessions.get(id).task);
    }

    public Optional<ServerPlayer> owner(BotId id) {
        return body(id).map(player -> sessions.get(id).owner);
    }

    // The channel can close off-thread between two server-thread reads, before LEAVE.
    // Commands already handle refusals. A running skill must also abort this actor's dispatch.
    private static final class ControlLost extends IllegalArgumentException {
        ControlLost() { super("Companion unavailable."); }
    }

    public ServerPlayer requireBody(BotId id) { return body(id).orElseThrow(ControlLost::new); }
    public ServerPlayer requireOwner(BotId id) { return owner(id).orElseThrow(ControlLost::new); }
    public TaskSlot requireTask(BotId id) { return task(id).orElseThrow(ControlLost::new); }

    public void notifyOwner(BotId id, ServerPlayer recipient, String suffix) {
        if (recipient == null || owner(id).orElse(null) != recipient) return;
        registry().currentName(recipient.getUUID(), id).ifPresent(name ->
                recipient.sendSystemMessage(Component.literal(name + suffix)));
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
        if (!player.isAlive()) return;
        for (var session : List.copyOf(sessions.values())) {
            if (session.player != player && session.owner != player) continue;
            var id = session.binding.id();
            if (sessions.get(id) != session || body(id).isEmpty()) continue;
            agents.event(id, Event.DAMAGED);
            guard.damage(id, player);
        }
    }

    public void stop(UUID owner, BotId id) {
        registry().binding(owner, id);
        var session = sessions.get(id);
        admissions.remove(id);
        respawns.cancelRequest(id);
        agents.cancel(id);
        // Queued summons are cancelled. A body already logging in must arrive with no inputs.
        // Leave is the distinct operation that cancels a live login or automatic respawn.
        if (session != null) session.task.stop();
    }

    public void waitHere(UUID owner, BotId id) {
        registry().binding(owner, id);
        var session = sessions.get(id);
        agents.cancel(id);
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
        if (agents.resume(owner, id)) return null;
        if (agents.suspended(id)) throw new IllegalArgumentException("Wait for the current conversation to finish.");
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
        return registry().currentName(recipient.getUUID(), id).map(name -> name + " stopped because " + reason);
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
        var vitals = Vitals.read(session.player);
        var all = Needs.observe(session.player, vitals, gaps);
        var requests = session.needs.requests(all);
        // Needs must still observe the rising edge, including simultaneous supply shortages.
        if (guard.observeHealth(id, vitals)) requests.remove(Needs.Kind.HEALTH);
        boolean ready = pause.isPresent() && gaps.isEmpty();
        session.notice = Needs.notice(all, pause.isPresent(), ready);
        boolean notify = pause.isPresent() && pause.get().notifyReady(gaps, requests);
        if (requests.isEmpty() && !notify) return;
        var name = registry().currentName(session.binding.owner(), id).orElseThrow(ControlLost::new);
        String prompt = notify ? "Ready. Use /minebot command resume " + name + "." : "";
        String message = (Needs.describe(requests) + " " + prompt).trim();
        session.owner.sendSystemMessage(Component.literal(name + " · " + message));
    }

    public void changingMode(ServerPlayer player) {
        requireThread();
        for (var session : List.copyOf(sessions.values())) {
            if (session.state == State.LEAVING || session.restore == null || session.restore.died()) continue;
            var id = session.binding.id();
            if (session.player == player) {
                // An old break, placement, or model result cannot inherit new abilities.
                agents.cancel(id);
                session.task.interrupt("companion mode changed");
                watch.forget(id);
            } else if (session.owner == player) {
                agents.disableFollow(id);
                session.task.revokeFollow();
                session.reportedSeparation = false;
            }
        }
    }

    public void onTransition(ServerPlayer player, String reason) {
        requireThread();
        if (player.level().getServer() != server || server.getPlayerList().getPlayer(player.getUUID()) != player) return;
        overhead.stopTracking(null, player);
        boolean owner = !CarpetBody.fake(player) && (!data.local || MineBot.originalHostConnection(player));
        boolean death = owner && reason.equals("death");
        boolean dismiss = owner && data.local && !death && !reason.equals("changed dimension");
        if (owner) cancelAdmissions(player.getUUID());
        for (var session : List.copyOf(sessions.values())) {
            if (session.state == State.LEAVING || session.owner != player && session.player != player) continue;
            var id = session.binding.id();
            if (session.owner == player && (dismiss || death && session.state != State.ONLINE)) {
                leave(id);
                continue;
            }
            // Capture direct follow before cancelling the conversation or revoking the local permit.
            boolean follow = (death || session.owner == player && reason.equals("changed dimension"))
                    && !agents.unresolvedHold(id)
                    && (session.task.continuousFollow() || session.task.followPending());
            if (death) session.ownerState = OwnerState.DEAD;
            agents.cancel(id);
            if (session.player == player) overhead.remove(id);
            watch.forget(id);
            session.work.forgetDrops();
            if (session.restore.died()) session.task.close();
            else session.task = session.task.transition(reason, follow);
        }
        if (owner && data.local) {
            if (dismiss) retireHost();
            else {
                workZone.revoke();
                if (death) {
                    generation++;
                    localModel.pause(player);
                }
            }
        }
    }

    public void onOwnerRespawn(ServerPlayer previous, ServerPlayer current) {
        requireThread();
        if (stopped || previous == current || CarpetBody.fake(previous) || CarpetBody.fake(current)
                || previous.level().getServer() != server || current.level().getServer() != server
                || !previous.nameAndId().equals(current.nameAndId()) || !previous.getUUID().equals(current.getUUID())
                || previous.connection == null || previous.connection != current.connection
                || data.local && !MineBot.originalHostConnection(current)
                || server.getPlayerList().getPlayer(current.getUUID()) != current) return;
        // Advance identity now so a second death before the next tick belongs to the right player.
        // Vanilla still has to assign listener.player and may switch the replacement to spectator.
        if (data.local) localModel.replace(previous, current);
        for (var session : sessions.values()) {
            if (session.owner != previous || session.connection != current.connection
                    || session.ownerState == OwnerState.ACTIVE || session.state != State.ONLINE
                    || session.restore.died()) continue;
            session.owner = current;
            session.ownerState = OwnerState.REPLACED;
        }
    }

    private boolean connected(Session session) {
        var player = session.owner;
        if (stopped || player.level().getServer() != server || session.connection != player.connection
                || !session.binding.owner().equals(player.getUUID())) return false;
        if (data.local || session.ownerState != OwnerState.ACTIVE) return CommandAccess.present(player);
        return player.connection != null && player.connection.player == player && !player.hasDisconnected()
                && !player.isRemoved() && CompanionModes.ownerAllowed(player)
                && server.getPlayerList().getPlayer(session.binding.owner()) == player && CommandAccess.admitted(player);
    }

    private boolean ownerPresent(Session session) {
        return session.ownerState == OwnerState.ACTIVE && session.owner.isAlive() && connected(session);
    }

    /** Tick only. A new entity cannot reuse the old player's authority, even on the same connection. */
    private boolean refreshBinding(Session session) {
        if (sessions.get(session.binding.id()) != session || !connected(session) || !isUsable(session.binding)) return false;
        if (session.state == State.ONLINE && !session.attempt.owns(session.player)) return false;
        if (session.ownerState == OwnerState.ACTIVE) return session.owner.isAlive();
        if (session.state != State.ONLINE) return false;
        if (!session.owner.isAlive() || session.restore.died()) return true;
        if (session.ownerState != OwnerState.REPLACED || !session.player.isAlive()
                || !CommandAccess.eligible(session.owner)) return false;
        session.ownerState = OwnerState.ACTIVE;
        return true;
    }

    private boolean authorized(Session session) {
        var b = session.binding;
        if (sessions.get(b.id()) != session || !ownerPresent(session)) return false;
        return isUsable(b);
    }

    public void join(UUID owner, BotId id) {
        admit(owner, id, false);
    }

    private void admit(UUID owner, BotId id, boolean reserved) {
        requireThread();
        var binding = data.registry.binding(owner, id);
        if (!isUsable(binding)) throw new IllegalArgumentException("Companion frozen. Check /minebot bot status.");
        respawns.requireAvailable(id);
        var player = server.getPlayerList().getPlayer(owner);
        if (player == null || CarpetBody.fake(player)) throw new IllegalArgumentException("Owner unavailable");
        var session = new Session(binding, player);
        if (!ownerPresent(session)) throw new IllegalArgumentException("Owner unavailable");
        if (sessions.containsKey(id)) return;
        if (!reserved && respawns.request(binding)) {
            admissions.remove(id);
            return;
        }
        var nonce = respawns.starting(binding);
        sessions.put(id, session);
        admissions.remove(id);
        session.restore = new SurvivalRestore(data.world, binding,
                pending.getOrDefault(id, CompletableFuture.completedFuture(null)), io, nonce);
        BooleanSupplier current = () -> session.state == State.JOINING && !session.restore.died()
                && authorized(session) && respawns.current(binding, nonce);
        session.attempt = new CarpetBody(server, binding, session.restore, current,
                () -> registry().bodyName(binding));
        session.attempt.spawn(id, skins).whenCompleteAsync((body, error) -> {
            if (sessions.get(id) != session) return;
            if (error == null && current.getAsBoolean() && session.attempt.owns(body) && body.isAlive()) {
                session.player = body;
                session.release();
                session.state = State.ONLINE;
                respawns.placed(session.player);
                return;
            }
            boolean notify = session.state == State.JOINING && ownerPresent(session);
            session.state = State.LEAVING;
            session.attempt.disconnect();
            finish(session);
            boolean handled = session.restore.died() || respawns.failed(id, error);
            if (notify && !handled) session.owner.sendSystemMessage(Component.literal(
                    "Companion is registered but offline. " + session.attempt.refusal()));
        }, server);
    }

    /** Use this overload for player requests. */
    public void leave(UUID owner, BotId id) {
        registry().binding(owner, id);
        respawns.cancel(id).whenCompleteAsync((ok, failure) -> {
            if (failure != null && !stopped) tell(owner, "Could not save the leave request. Preserve the world backup.");
        }, server);
        leave(id);
    }

    /** Trusted lifecycle cleanup must still work if authorization has already been revoked. */
    public void leave(BotId id) {
        requireThread();
        admissions.remove(id);
        agents.depart(id);
        Session session = sessions.get(id);
        if (session == null || session.state == State.LEAVING) return;
        if (session.player != null && session.restore.died()) {
            session.task.close();
            return; // Carpet owns death removal. onLeave and finish settle the original receipt.
        }
        session.state = State.LEAVING;
        overhead.remove(id);
        session.task.close();
        // An outstanding admission owns its own cleanup, including reentrant cancellation during placement.
        session.attempt.disconnect();
        if (session.player == null) return;
        finish(session);
    }

    private void finish(Session session) {
        session.task.close();
        var id = session.binding.id();
        if (sessions.remove(id, session)) {
            overhead.remove(id);
            watch.forget(id);
            pending.put(id, respawns.settle(id, session.restore));
        }
    }

    public void onLeave(ServerPlayer player) {
        requireThread();
        var current = server.getPlayerList().getPlayer(player.getUUID());
        if (player.level().getServer() != server || current != null && current != player) return;
        overhead.stopTracking(null, player);
        if (!CarpetBody.fake(player)) {
            if (data.local && MineBot.originalHostConnection(player)) retireHost();
            data.identity.remember(player.nameAndId());
            cancelAdmissions(player.getUUID());
            announced.remove(player.getUUID());
        }
        for (Session session : List.copyOf(sessions.values())) {
            if (session.owner == player) leave(session.binding.id());
            if (session.player == player) {
                agents.depart(session.binding.id());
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
        for (Session session : sessions.values()) {
            var id = session.binding.id();
            // A dead owner's verified connection can retain a visible body, never command authority.
            boolean retained = session.ownerState == OwnerState.DEAD && session.owner.isDeadOrDying()
                    && connected(session) && isUsable(session.binding);
            if (session.state == State.ONLINE && !session.restore.died() && session.attempt.owns(session.player)
                    && session.player.isAlive() && (retained || authorized(session)))
                overhead.tick(id, session.player, session.task);
            else overhead.remove(id);
        }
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
        if (data.local || server.isDedicatedServer()) {
            for (var online : server.getPlayerList().getPlayers())
                if (!announced.contains(online.getUUID()) && !CarpetBody.fake(online)) announceFrozen(online);
        }
        var stats = stats();
        int searches = 0;
        reservations.beginTick();
        // Stable precedence for two bodies entering the same unoccupied passage this tick.
        var ordered = sessions.values().stream().sorted(Comparator.comparing(s -> s.binding.id().value())).toList();
        for (Session session : ordered) {
            BotId id = session.binding.id();
            if (sessions.get(id) != session) continue;
            if (session.state == State.LEAVING && session.player != null && !session.attempt.present())
                finish(session);
            else if (!refreshBinding(session)) leave(id);
            else if (session.state == State.JOINING) {
                session.attempt.tick();
                if (session.state == State.JOINING) respawns.waitingFor(id, session.attempt.waitingReason());
            } else if (session.state == State.ONLINE && !session.restore.died() && session.ownerState == OwnerState.ACTIVE) {
                var origin = session.task;
                try {
                    guard.tick(id);
                    if (requireTask(id) != origin) continue;
                    if (origin.followPending() && !canFollow(session.binding.owner())) origin.revokeFollow();
                    boolean separated = origin.followPending() && session.owner.level() != session.player.level();
                    if (separated && !session.reportedSeparation)
                        notifyOwner(id, session.owner, " · Waiting for you in my dimension.");
                    session.reportedSeparation = separated;
                    if (origin.followPending() && !agents.suspended(id) && guard.safeToResume(id)) {
                        try {
                            runner.issue(session.binding.owner(), id, new Step("follow", "owner", 0));
                        } catch (IllegalArgumentException refused) {
                            // Admission rechecks the world. Retry only while the same unclaimed intent survives.
                        }
                    }
                    if (session.state == State.ONLINE && !agents.suspended(id)) {
                        long start = System.nanoTime();
                        runner.tick(id);
                        stats.runner(System.nanoTime() - start);
                        if (session.work.searching()) searches++;
                    }
                    if (requireTask(id) == origin) checkNeeds(session);
                } catch (ControlLost lost) {
                    // A reentrant death, transfer or replacement owns its own cleanup.
                    if (sessions.get(id) == session && session.task == origin && session.state == State.ONLINE
                            && session.ownerState == OwnerState.ACTIVE && !session.restore.died()
                            && (!session.attempt.owns(session.player) || !authorized(session))) leave(id);
                }
            }
        }
        respawns.tick();
        admissions.advance(this::tryJoin);
        requests.tick();
        actions.observeEvents();
        agents.tick();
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
        respawns.close();
        agents.endSession();
        for (var owner : List.copyOf(creations.keySet())) cancelAdmissions(owner);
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
            if (session.attempt.present() && (session.player == null || session.restore.died()))
                session.attempt.disconnect();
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
