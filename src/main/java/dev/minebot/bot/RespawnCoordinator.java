package dev.minebot.bot;

import dev.minebot.MineBot;
import dev.minebot.bot.BodySave.Death;
import dev.minebot.bot.BodySave.Mode;
import dev.minebot.bot.BotRegistry.Binding;
import dev.minebot.carpet.CarpetBody;
import dev.minebot.command.CommandAccess;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.function.*;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.LoggerFactory;

/** One world. Only the server thread advances deaths. Disk writes participate in the normal admission barrier. */
public final class RespawnCoordinator {
    record Snapshot(Map<Binding, Death> deaths, Map<BotId, String> faults) {
        Snapshot(Map<Binding, Death> deaths) { this(deaths, Map.of()); }
    }

    static Snapshot scan(Path world, List<Binding> registered) throws IOException {
        Map<Binding, Death> deaths = new LinkedHashMap<>();
        Map<BotId, String> faults = new HashMap<>();
        for (var binding : registered) {
            try {
                new BodySave(world, binding).death().ifPresent(death -> deaths.put(binding, death));
            } catch (IOException | RuntimeException invalid) {
                String reason = "Unavailable companion receipt. Preserve the player save and inspect minebot/*.state.";
                if (invalid instanceof BodySave.AnchorLock) reason = invalid.getMessage();
                faults.put(binding.id(), reason);
                LoggerFactory.getLogger(RespawnCoordinator.class).error("Locked {}.state. {}", binding.body(), reason);
            }
        }
        return new Snapshot(Collections.unmodifiableMap(deaths), Map.copyOf(faults));
    }

    record Access(Predicate<Binding> present, Predicate<Binding> usable, BiConsumer<UUID, BotId> join,
                  Predicate<BotId> offline, BiConsumer<Binding, String> notifyOwner, BooleanSupplier hardcore) {}

    /** Only a recoverable condition may trigger another automatic attempt. */
    public static final class Retry extends RuntimeException {
        public Retry(String reason) { super(reason); }
    }

    private static final class Entry {
        final Binding binding;
        final UUID nonce;
        final long since = System.nanoTime();
        Mode mode;
        boolean removing;
        boolean joining;
        boolean blocked;
        int retry;
        long next;
        String reason;
        String notified;
        BodySave.Publication publication;
        CompletableFuture<Void> cancellation;

        Entry(Binding binding, Death death, boolean removing) {
            this.binding = binding;
            nonce = death.id();
            mode = death.mode();
            this.removing = removing;
            reason = removing ? "waiting for removal and save verification" : "waiting for owner";
        }

        boolean waiting() { return !blocked && mode == Mode.AUTO; }

        String status() {
            if (mode == Mode.HARDCORE) return "dead (hardcore mode, revival disabled)";
            if (blocked) return reason;
            if (mode == Mode.MANUAL) return "offline after death";
            return "respawning, " + reason;
        }
    }

    private final Path world;
    private final Executor io;
    private final Map<BotId, CompletableFuture<Void>> pending;
    private final Access access;
    private final Map<BotId, String> faults;
    private final Map<BotId, Entry> entries = new LinkedHashMap<>();
    private final Map<BotId, UUID> lastDeath = new HashMap<>();
    private boolean closed;
    private long clock;

    RespawnCoordinator(MinecraftServer server, Path world, Snapshot initial, Executor io,
                       Map<BotId, CompletableFuture<Void>> pending, Predicate<Binding> usable,
                       BiConsumer<UUID, BotId> join, Predicate<BotId> offline, Function<Binding, String> display) {
        this(world, initial, io, pending, new Access(b -> {
            var owner = server.getPlayerList().getPlayer(b.owner());
            return owner != null && !CarpetBody.fake(owner) && owner.isAlive() && !owner.isRemoved()
                    && !owner.hasDisconnected() && (!BotRegistry.local(b) || MineBot.localOwner(owner))
                    && (!server.isDedicatedServer() || CommandAccess.eligible(owner));
        }, usable, join, offline, (b, text) -> {
            var owner = server.getPlayerList().getPlayer(b.owner());
            if (owner != null && usable.test(b))
                owner.sendSystemMessage(Component.literal(display.apply(b) + " · " + text));
        }, server::isHardcore));
    }

    RespawnCoordinator(Path world, Snapshot initial, Executor io,
                       Map<BotId, CompletableFuture<Void>> pending, Access access) {
        this.world = world;
        this.io = io;
        this.pending = pending;
        this.access = access;
        faults = initial.faults;
        initial.deaths.forEach((b, d) -> {
            var entry = new Entry(b, d, false);
            entries.put(b.id(), entry);
            lastDeath.put(b.id(), d.id());
            if (access.hardcore.getAsBoolean() && d.mode() != Mode.HARDCORE) change(entry, Mode.HARDCORE);
        });
    }

    public void onDeath(ServerPlayer player) {
        var restore = SurvivalRestore.dying(player);
        if (restore != null) onDeath(restore.binding(), restore.death());
    }

    void onDeath(Binding binding, Death death) {
        if (closed || death.id().equals(lastDeath.get(binding.id()))) return;
        lastDeath.put(binding.id(), death.id());
        entries.put(binding.id(), new Entry(binding, death, true));
    }

    public Optional<String> status(BotId id) {
        if (faults.containsKey(id)) return Optional.of(faults.get(id));
        return Optional.ofNullable(entries.get(id)).map(Entry::status);
    }

    public void requireAvailable(BotId id) {
        if (faults.containsKey(id)) throw new IllegalArgumentException(faults.get(id));
        var entry = entries.get(id);
        if (entry != null && (entry.mode == Mode.HARDCORE || entry.blocked))
            throw new IllegalArgumentException(entry.status());
    }

    public boolean waiting(BotId id) {
        var entry = entries.get(id);
        return !closed && entry != null && entry.waiting();
    }

    public void tick() {
        if (closed || entries.isEmpty()) return;
        clock++;
        var busy = new HashSet<UUID>();
        for (var entry : entries.values()) if (entry.joining) busy.add(entry.binding.owner());
        // An owner's companions share a spawn block. Never race two asynchronous claims for its last charge.
        for (var entry : List.copyOf(entries.values())) {
            var b = entry.binding;
            var id = b.id();
            if (closed || entries.get(id) != entry || !access.present.test(b)) continue;
            if (!access.usable.test(b)) {
                cancel(id);
                continue;
            }
            if (entry.mode == Mode.HARDCORE || entry.blocked) {
                notify(entry);
                continue;
            }
            var settlement = pending.get(id);
            if (settlement != null && settlement.isCompletedExceptionally()) {
                block(entry, "logout verification failed, preserve the save and inspect the body receipt");
                continue;
            }
            if (!entry.waiting()) continue;
            if (entry.joining || clock < entry.next) {
                if (System.nanoTime() - entry.since >= 1_000_000_000L) notify(entry);
                continue;
            }
            if (!busy.add(b.owner())) {
                entry.reason = "waiting for another companion at your spawn";
                if (System.nanoTime() - entry.since >= 1_000_000_000L) notify(entry);
                continue;
            }
            // Reserve the owner's turn before checking worker readiness. Callback order, not disk speed,
            // decides who can use the last charge. A backoff still yields the turn to other companions.
            if (entry.removing || !access.offline.test(id) || settlement != null && !settlement.isDone()) {
                entry.reason = "waiting for removal and save verification";
                if (System.nanoTime() - entry.since >= 1_000_000_000L) notify(entry);
                continue;
            }
            entry.joining = true;
            if (entry.retry == 0) entry.reason = "checking saved data and spawn area";
            try {
                access.join.accept(b.owner(), id);
            } catch (IllegalArgumentException unavailable) {
                entry.joining = false;
                entry.reason = "waiting for owner permission";
            }
        }
    }

    private void notify(Entry entry) {
        String status = entry.status();
        if (status.equals(entry.notified)) return;
        access.notifyOwner.accept(entry.binding, status);
        entry.notified = status;
    }

    private void block(Entry entry, String reason) {
        entry.blocked = true;
        entry.reason = reason;
        if (access.present.test(entry.binding) && access.usable.test(entry.binding)) notify(entry);
    }

    void starting(Binding binding) {
        var entry = entries.get(binding.id());
        if (entry == null || !entry.binding.equals(binding)) return;
        // Do not publish AUTO while the new claim is still queued. An unused claim publishes its final mode once.
        if (entry.mode == Mode.MANUAL) entry.mode = Mode.AUTO;
        entry.publication = null;
        entry.cancellation = null;
        entry.joining = true;
    }

    void placed(ServerPlayer player) {
        var id = SurvivalRestore.managedId(player);
        if (id != null) placed(id, SurvivalRestore.spawnReason(player));
    }

    void placed(BotId id, String spawn) {
        var entry = entries.get(id);
        if (entry == null || entry.removing || !entry.joining) return;
        entries.remove(id);
        if (spawn.isBlank()) return;
        long elapsed = (System.nanoTime() - entry.since) / 1_000_000;
        LoggerFactory.getLogger(RespawnCoordinator.class).info("Companion respawn completed in {} ms", elapsed);
        if (!closed && access.present.test(entry.binding) && access.usable.test(entry.binding))
            access.notifyOwner.accept(entry.binding, "respawned " + spawn + ", standing by (" + elapsed + " ms)");
    }

    boolean failed(BotId id, Throwable failure) {
        var entry = entries.get(id);
        if (entry == null) return false;
        entry.joining = false;
        if (closed || !entry.waiting() || entry.removing) return true;
        while (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
        if (failure instanceof Retry retry) {
            entry.reason = retry.getMessage();
            entry.next = clock + switch (entry.retry++) {
                case 0 -> 20;
                case 1 -> 40;
                case 2 -> 100;
                default -> 200;
            };
            if (System.nanoTime() - entry.since >= 1_000_000_000L && access.present.test(entry.binding)) notify(entry);
        } else if (failure != null && access.present.test(entry.binding)) {
            var trace = failure.getStackTrace();
            LoggerFactory.getLogger(RespawnCoordinator.class).warn("Respawn failed with {} at {}",
                    failure.getClass().getSimpleName(), trace.length == 0 ? "unknown" : trace[0]);
            block(entry, "respawn paused, check identity, saved player and anchor receipts");
        }
        return true;
    }

    public CompletableFuture<Void> cancel(BotId id) {
        var entry = entries.get(id);
        if (entry == null || entry.mode == Mode.HARDCORE) return CompletableFuture.completedFuture(null);
        if (entry.cancellation != null) return entry.cancellation;
        if (entry.mode == Mode.MANUAL) return CompletableFuture.completedFuture(null);
        entry.mode = Mode.MANUAL;
        if (entry.removing || entry.joining || !access.offline.test(id)) {
            entry.cancellation = new CompletableFuture<>();
        } else {
            // If the prior publication already committed, acknowledge leave only after a new durable update.
            if (entry.publication == null || !entry.publication.cancel()) enqueue(entry);
            entry.cancellation = pending.get(id);
        }
        return entry.cancellation;
    }

    private void change(Entry entry, Mode mode) {
        entry.mode = mode;
        if (!entry.removing && access.offline.test(entry.binding.id())) enqueue(entry);
    }

    private void enqueue(Entry entry) {
        var id = entry.binding.id();
        var previous = pending.getOrDefault(id, CompletableFuture.completedFuture(null));
        pending.put(id, persist(entry, previous));
    }

    CompletableFuture<Void> settle(BotId id, SurvivalRestore restore) {
        var entry = entries.get(id);
        if (entry == null) return restore.finish();
        entry.publication = new BodySave.Publication();
        if (entry.mode == Mode.MANUAL) entry.publication.cancel();
        return afterRelease(id, restore.finish(entry.publication));
    }

    /** Called even after close. Finish any cancellation that raced the removal or an admission. */
    CompletableFuture<Void> afterRelease(BotId id, CompletableFuture<Void> removal) {
        var entry = entries.get(id);
        if (entry == null) return removal;
        entry.removing = false;
        entry.joining = false;
        var cancellation = entry.cancellation;
        if (cancellation != null) removal.whenComplete((ignored, error) -> {
            if (error == null) cancellation.complete(null);
            else cancellation.completeExceptionally(error);
        });
        return removal;
    }

    private CompletableFuture<Void> persist(Entry entry, CompletableFuture<Void> previous) {
        var mode = entry.mode;
        return previous.thenRunAsync(() -> {
            try {
                new BodySave(world, entry.binding).mode(entry.nonce, mode);
            } catch (IOException failure) {
                LoggerFactory.getLogger(RespawnCoordinator.class).error("Could not verify companion death receipt.");
                throw new UncheckedIOException(failure);
            }
        }, io);
    }

    public void close() { closed = true; }
}
