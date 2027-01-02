package dev.minebot;

import dev.minebot.bot.LocalRegistration;
import dev.minebot.bot.SessionManager;
import dev.minebot.carpet.CarpetBody;
import dev.minebot.command.CommandAccess;
import dev.minebot.command.Order;
import dev.minebot.compat.WorldApi;
import dev.minebot.mixin.ListenerConnection;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.function.Consumer;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.LoggerFactory;

/** One integrated server instance. All session state belongs to the server thread. */
final class LocalSessions {
    private final MinecraftServer server;
    private final Path world;
    private final Path skins;
    private final NameAndId host;
    private final UUID originalOwner;
    private final HostLink<Connection, ServerPlayer> transport = new HostLink<>();
    private final Set<NameAndId> earlyVisitors = new HashSet<>();
    private boolean published;
    private boolean disabled;
    private WorldLease lease;
    private ServerPlayer requester;
    private Order pending;
    private Consumer<SessionManager> ready;
    private Consumer<String> accepted;
    private boolean checked;
    private CompletableFuture<SessionManager.Prepared> loading;

    LocalSessions(MinecraftServer server, Path skins) {
        this.server = server;
        this.skins = skins;
        world = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        host = new NameAndId(server.getSingleplayerProfile());
        // An absent saved player may use the host. An unreadable saved identity disables this session.
        originalOwner = WorldApi.originalOwner(server.getWorldData(), host.id()).orElse(null);
        disabled = originalOwner == null;
    }

    static final class HostLink<C, P> {
        private C original;
        private P active;

        void capture(C link, P player, boolean memory, boolean fake) {
            if (original == null && memory && !fake) {
                original = link;
                active = player;
            }
        }

        boolean current(C link, P player) {
            return original != null && original == link && active == player;
        }

        void replace(C link, P previous, P current) {
            if (current(link, previous)) active = current;
        }
    }

    static boolean matches(NameAndId host, UUID originalOwner, NameAndId player) {
        return host != null && host.equals(player) && (originalOwner == null || host.id().equals(originalOwner));
    }

    // Respawn replaces the player entity, never the original local transport.
    void connected(ServerPlayer player) {
        if (disabled || CarpetBody.fake(player) || player.connection == null
                || player.connection.player != player || player.level().getServer() != server) return;
        var link = ((ListenerConnection) player.connection).minebot$connection();
        if (matches(host, originalOwner, player.nameAndId())) {
            transport.capture(link, player, link.isMemoryConnection(), CarpetBody.fakeConnection(link));
            if (transport.current(link, player)) return;
        }
        if (CarpetBody.fakeConnection(link)) return;
        MineBot.sessions(server).ifPresentOrElse(manager -> manager.visitor(player.nameAndId()),
                () -> earlyVisitors.add(player.nameAndId()));
    }

    boolean owner(ServerPlayer player) {
        return !player.isRemoved() && player.isAlive() && present(player);
    }

    /** A death screen retains the original connection but cannot issue commands. */
    boolean present(ServerPlayer player) {
        if (!server.isSameThread() || disabled || !server.isRunning() || server.isStopped()
                || CarpetBody.fake(player) || player.level().getServer() != server
                || !CommandAccess.retainedEntity(player) || player.gameMode() != GameType.SURVIVAL
                || player.connection == null || player.connection.player != player || player.hasDisconnected()
                || !player.connection.isAcceptingMessages() || server.getSingleplayerProfile() == null) return false;
        var connection = ((ListenerConnection) player.connection).minebot$connection();
        if (!transport.current(connection, player) || connection.getPacketListener() != player.connection
                || !connection.isConnected() || !server.getConnection().getConnections().contains(connection)
                || !connection.isMemoryConnection() || CarpetBody.fakeConnection(connection)) return false;
        return host.equals(new NameAndId(server.getSingleplayerProfile()))
                && matches(host, originalOwner, player.nameAndId()) && host.id().equals(player.getUUID())
                && server.getPlayerList().getPlayer(host.id()) == player;
    }

    static boolean firstJoin(Order order) {
        return order.operation().equals("join") && order.targets("MineBot");
    }

    static void checkNewName(Order command, String ownerName) {
        // Protect the real player's account under both vanilla and companion name rules.
        if ((firstJoin(command) || command.operation().equals("create"))
                && (command.targets(ownerName) || command.selector().equalsIgnoreCase(ownerName)))
            throw new IllegalArgumentException("Companion name conflicts with your player name. "
                    + "Use /minebot bot create <anotherName>.");
    }

    private boolean requiresStore() {
        if (pending == null) return false;
        return firstJoin(pending) || pending.operation().equals("create")
                || pending.operation().equals("limit") && !pending.query()
                || pending.operation().equals("model") && !Set.of("status", "test", "off").contains(pending.setting());
    }

    boolean handle(ServerPlayer source, Order order, Consumer<String> success, Consumer<SessionManager> continuation) {
        if (!owner(source)) return true;
        if (MineBot.sessions(server).isPresent()) return false;
        if (requester != null && pending != null) {
            if (requester == source && order.stopping()
                    && (order.all() || order.targets(pending.selector()))) {
                cancel();
                success.accept("Companion request cancelled.");
            } else source.sendSystemMessage(Component.literal("Preparing MineBot. Please try again shortly."));
            return true;
        }
        checkNewName(order, host.name());
        if (requester == null) start(source);
        pending = order;
        ready = continuation;
        accepted = success;
        return true;
    }

    private void start(ServerPlayer source) {
        requester = source;
        lease = new WorldLease(world);
    }

    /** Even an owner who sends no commands can have an outstanding survival respawn. */
    void tick() {
        if (disabled) return;
        if (server.isPublished() && !published) resetForLan();
        published = server.isPublished();
        if (requester == null) {
            if (checked || MineBot.sessions(server).isPresent()) return;
            var player = server.getPlayerList().getPlayer(host.id());
            if (player == null || !owner(player)) return;
            start(player);
        }
        if (!owner(requester)) {
            cancel();
            return;
        }
        if (!lease.ready()) return;
        if (loading == null) {
            loading = prepare(world, host.id(), skins, requiresStore());
            return;
        }
        if (!loading.isDone()) return;
        var source = requester;
        var command = pending;
        var continuation = ready;
        SessionManager manager;
        try {
            var data = loading.join();
            checked = true;
            if (data == null) {
                loading = null;
                if (requiresStore()) return; // A create arrived during the read-only existence check.
                if (command != null) emptyResponse(source, command);
                cancel();
                return;
            }
            manager = MineBot.activate(server, data);
            loading = null;
            requester = null;
            pending = null;
            ready = null;
            accepted = null;
            earlyVisitors.forEach(manager::visitor);
            earlyVisitors.clear();
        } catch (RuntimeException unavailable) {
            checked = true;
            cancel();
            deactivate();
            if (owner(source)) source.sendSystemMessage(Component.literal(
                    "Cannot verify saved data. Preserve the save and check the owner and matching world backup."));
            return;
        }
        if (continuation != null && owner(source)) continuation.accept(manager);
    }

    private void emptyResponse(ServerPlayer source, Order command) {
        String quota = "Registered 0 / 1 · Frozen 0 · Available 1";
        String first = "No registered companions. Use /minebot bot join MineBot or /minebot bot create <name>.";
        String response = switch (command.operation()) {
            case "limit" -> command.selector().isEmpty() || command.selector().equalsIgnoreCase(host.name())
                    || command.selector().equalsIgnoreCase(host.id().toString()) ? quota : null;
            case "status" -> command.all() && (command.value().isEmpty() || command.value().equals("1"))
                    ? "Online 0 · " + quota + " · Page 1/1\n" + first : null;
            case "model" -> command.setting().equals("status") ? "Model off. Use /minebot config model setup." : null;
            case "work" -> command.setting().equals("status") ? "Work area off. Join a companion first." : null;
            default -> null;
        };
        if (response != null) accepted.accept(response);
        else source.sendSystemMessage(Component.literal(switch (command.operation()) {
            case "limit" -> "Use the original host's name.";
            case "model" -> "Model off. Use /minebot config model setup.";
            case "work" -> "Work area off. Join a companion first.";
            default -> first;
        }));
    }

    private static CompletableFuture<SessionManager.Prepared> prepare(Path world, UUID owner, Path skins, boolean create) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                if (!create && Files.notExists(world.resolve("minebot/local.json"), LinkOption.NOFOLLOW_LINKS)) return null;
                return SessionManager.prepareLocal(LocalRegistration.prepare(world, owner), world, skins);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }, task -> Thread.ofPlatform().daemon(false).name("minebot-local-open").start(task));
    }

    boolean originalConnection(ServerPlayer player) {
        return player.connection != null && transport.current(((ListenerConnection) player.connection).minebot$connection(), player);
    }

    void respawn(ServerPlayer previous, ServerPlayer current) {
        // Vanilla updates listener.player after AFTER_RESPAWN. present() still denies access until then.
        if (!originalConnection(previous) || previous.connection != current.connection
                || previous.level().getServer() != server || current.level().getServer() != server
                || CarpetBody.fake(current) || !matches(host, originalOwner, current.nameAndId())
                || server.getPlayerList().getPlayer(host.id()) != current) return;
        transport.replace(((ListenerConnection) current.connection).minebot$connection(), previous, current);
    }

    void transition(ServerPlayer player) {
        if (requester == player) cancel();
    }

    boolean joinPending(ServerPlayer source) {
        return requester == source && pending != null && owner(source);
    }

    boolean cancelJoin(ServerPlayer source) {
        if (!joinPending(source)) return false;
        cancel();
        return true;
    }

    private void cancel() {
        if (requester == null) return;
        requester = null;
        ready = null;
        accepted = null;
        pending = null;
        lease.releaseAfter(loading == null ? CompletableFuture.completedFuture(null) : discard(loading));
        loading = null;
        lease = null;
    }

    static CompletableFuture<Void> discard(CompletableFuture<SessionManager.Prepared> loading) {
        return loading.thenAcceptAsync(prepared -> {
            try {
                if (prepared != null) prepared.close();
            } catch (RuntimeException failure) {
                LoggerFactory.getLogger(LocalSessions.class).error("Could not close local companion profiles");
                throw failure;
            }
        }, task -> Thread.ofPlatform().daemon(false).name("minebot-local-close").start(task));
    }

    private void deactivate() {
        if (lease == null) return;
        lease.releaseAfter(MineBot.deactivate(server));
        lease = null;
    }

    void beforeLan() {
        // The menu calls from the client thread. /publish can already be on the server thread.
        if (server.isRunning() && !server.isStopped()) server.executeBlocking(() -> {
            resetForLan();
            published = true;
        });
    }

    private void resetForLan() {
        cancel();
        MineBot.sessions(server).ifPresent(SessionManager::beforeLan);
    }

    void close() {
        disabled = true;
        cancel();
        deactivate();
    }
}
