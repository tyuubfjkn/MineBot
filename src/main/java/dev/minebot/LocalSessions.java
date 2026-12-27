package dev.minebot;

import dev.minebot.bot.LocalRegistration;
import dev.minebot.bot.SessionManager;
import dev.minebot.carpet.CarpetBody;
import dev.minebot.command.Envelope;
import dev.minebot.compat.WorldApi;
import dev.minebot.mixin.ListenerConnection;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.Locale;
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
    private final HostLink<Connection> transport = new HostLink<>();
    private final Set<NameAndId> earlyVisitors = new HashSet<>();
    private boolean published;
    private boolean disabled;
    private WorldLease lease;
    private ServerPlayer requester;
    private String selector;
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

    static final class HostLink<C> {
        private C original;

        void capture(C link, boolean memory, boolean fake) {
            if (original == null && memory && !fake) original = link;
        }

        boolean current(C link) {
            return original != null && original == link;
        }
    }

    static boolean matches(NameAndId host, UUID originalOwner, NameAndId player) {
        return host != null && host.equals(player) && (originalOwner == null || host.id().equals(originalOwner));
    }

    // Respawn replaces the player entity, never the original local transport.
    void connected(ServerPlayer player) {
        if (disabled || CarpetBody.fake(player) || player.connection == null) return;
        var link = ((ListenerConnection) player.connection).minebot$connection();
        if (matches(host, originalOwner, player.nameAndId())) {
            transport.capture(link, link.isMemoryConnection(), CarpetBody.fakeConnection(link));
            if (transport.current(link)) return;
        }
        if (CarpetBody.fakeConnection(link)) return;
        MineBot.sessions(server).ifPresentOrElse(manager -> manager.visitor(player.nameAndId()),
                () -> earlyVisitors.add(player.nameAndId()));
    }

    boolean owner(ServerPlayer player) {
        if (!server.isSameThread() || disabled || !server.isRunning() || server.isStopped()
                || CarpetBody.fake(player) || player.level() != server.overworld()
                || !player.isAlive() || player.isRemoved() || player.gameMode() != GameType.SURVIVAL
                || player.connection == null || player.connection.player != player || player.hasDisconnected()
                || !player.connection.isAcceptingMessages() || server.getSingleplayerProfile() == null) return false;
        var connection = ((ListenerConnection) player.connection).minebot$connection();
        if (!transport.current(connection) || connection.getPacketListener() != player.connection
                || !connection.isConnected() || !server.getConnection().getConnections().contains(connection)
                || !connection.isMemoryConnection() || CarpetBody.fakeConnection(connection)) return false;
        return host.equals(new NameAndId(server.getSingleplayerProfile()))
                && matches(host, originalOwner, player.nameAndId()) && host.id().equals(player.getUUID())
                && server.getPlayerList().getPlayer(host.id()) == player;
    }

    static String joinName(Envelope command, String ownerName) {
        if (!command.message().equals("join")) return null;
        var name = Normalizer.normalize(command.selector(), Normalizer.Form.NFKC);
        if (name.contains(",") || name.equalsIgnoreCase("all")) return null;
        if (name.equalsIgnoreCase(Normalizer.normalize(ownerName, Normalizer.Form.NFKC)))
            throw new IllegalArgumentException("Companion name conflicts with your player name. "
                    + "Use the saved companion's distinct name or change your player name.");
        return command.selector();
    }

    private static String key(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    boolean handle(ServerPlayer source, String tail) {
        if (!owner(source)) return true;
        if (MineBot.sessions(server).isPresent()) return false;
        var command = Envelope.parse(tail);
        if (requester != null) {
            if (requester == source && (command.message().equals("leave") || command.message().equals("stop"))
                    && (key(command.selector()).equals(key(selector)) || key(command.selector()).equals("all"))) {
                cancel();
                source.sendSystemMessage(Component.literal("Companion join cancelled."));
            } else {
                source.sendSystemMessage(Component.literal("A companion join is already pending."));
            }
        } else if (joinName(command, host.name()) == null) {
            source.sendSystemMessage(Component.literal("Use /ai MineBot {join} or the saved companion name."));
        } else {
            lease = new WorldLease(world);
            requester = source;
            selector = command.selector();
            source.sendSystemMessage(Component.literal(lease.ready() ? "Preparing companion…"
                    : "Saving companion from the previous session. Waiting to join…"));
        }
        return true;
    }

    /** Poll on the server thread. A cancelled request never leaves a callback queued on a stopped server. */
    void tick() {
        if (disabled) return;
        // Also handle publication performed by another mod without the vanilla menu hook.
        if (server.isPublished() && !published) resetForLan();
        published = server.isPublished();
        if (requester == null) return;
        if (!owner(requester)) {
            cancel();
            return;
        }
        if (!lease.ready()) return;
        if (loading == null) {
            loading = prepare(world, host.id(), selector, skins);
            return;
        }
        if (!loading.isDone()) return;
        var source = requester;
        try {
            var manager = MineBot.activate(server, loading.join());
            loading = null; // The manager now owns the lock.
            requester = null;
            earlyVisitors.forEach(manager::visitor);
            earlyVisitors.clear();
            try {
                var id = manager.registry().resolve(host.id(), selector).getFirst();
                manager.join(host.id(), id);
                source.sendSystemMessage(Component.literal(selector + " is joining."));
            } catch (IllegalArgumentException conflict) {
                // Keep the authenticated roster visible. Only an offline rename may repair a nickname.
                source.sendSystemMessage(Component.literal(
                        "Companion unavailable. For a player name conflict, rename it in MineBot and join again. "
                        + "For an identity conflict, check the matching world backup."));
            }
        } catch (RuntimeException unavailable) {
            cancel();
            deactivate();
            if (owner(source)) source.sendSystemMessage(Component.literal(
                    "Companion unavailable. Check the name, owner and matching world backup."));
        }
    }

    private static CompletableFuture<SessionManager.Prepared> prepare(Path world, UUID owner, String name, Path skins) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return SessionManager.prepareLocal(LocalRegistration.open(world, owner, name), world, skins);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }, task -> Thread.ofPlatform().daemon(false).name("minebot-local-open").start(task));
    }

    boolean originalConnection(ServerPlayer player) {
        return player.connection != null && transport.current(((ListenerConnection) player.connection).minebot$connection());
    }

    void transition(ServerPlayer player) {
        if (requester == player) cancel();
        if (originalConnection(player)) MineBot.sessions(server).ifPresent(SessionManager::retireHost);
    }

    boolean joinPending(ServerPlayer source) {
        return requester == source && owner(source);
    }

    boolean cancelJoin(ServerPlayer source) {
        if (!joinPending(source)) return false;
        cancel();
        return true;
    }

    private void cancel() {
        if (requester == null) return;
        requester = null;
        lease.releaseAfter(loading == null ? CompletableFuture.completedFuture(null) : discard(loading));
        loading = null;
        lease = null;
    }

    static CompletableFuture<Void> discard(CompletableFuture<SessionManager.Prepared> loading) {
        return loading.thenAcceptAsync(prepared -> {
            try {
                prepared.close();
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
