package dev.minebot;

import dev.minebot.bot.SessionManager;
import dev.minebot.bot.SurvivalRestore;
import dev.minebot.carpet.CarpetBody;
import dev.minebot.command.MineBotCommand;
import dev.minebot.command.Order;
import java.util.function.Consumer;
import dev.minebot.compat.FabricHooks;
import dev.minebot.display.CompanionName;
import dev.minebot.panel.PanelServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.LoggerFactory;

public final class MineBot implements ModInitializer {
    private static volatile boolean ready;
    private static final Map<MinecraftServer, SessionManager> ACTIVE = new ConcurrentHashMap<>();
    private static final Map<MinecraftServer, LocalSessions> LOCAL = new ConcurrentHashMap<>();
    private static final Map<MinecraftServer, CompletableFuture<SessionManager.Prepared>> LOADING = new ConcurrentHashMap<>();

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, context, selection) -> MineBotCommand.register(dispatcher));
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (integrated(server)) {
                if (server.getSingleplayerProfile() != null)
                    LOCAL.put(server, new LocalSessions(server, FabricLoader.getInstance().getConfigDir()
                            .resolve("minebot/skins.json")));
                return;
            }
            Path config = FabricLoader.getInstance().getConfigDir().resolve("minebot/bots.json");
            Path data = FabricLoader.getInstance().getGameDir().resolve("minebot-data");
            Path world = server.getWorldPath(LevelResource.ROOT);
            LOADING.put(server, CompletableFuture.supplyAsync(() -> {
                try {
                    return Files.notExists(config) ? null : SessionManager.prepare(config, world, data);
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            }).exceptionally(error -> {
                LoggerFactory.getLogger(MineBot.class).error("MineBot disabled. Check bots.json and world profiles.");
                return null;
            }));
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            var local = LOCAL.get(server);
            if (local != null) local.connected(handler.player);
        });
        ServerTickEvents.START_SERVER_TICK.register(MineBot::onServerTick);
        ServerTickEvents.END_SERVER_TICK.register(server -> sessions(server).ifPresent(SessionManager::endTick));
        ServerChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> sessions(level.getServer())
                .ifPresent(manager -> manager.watch().unload(level, chunk.getPos())));
        FabricHooks.onUnload((server, level) -> sessions(server)
                .ifPresent(manager -> manager.watch().unload(level, null)));
        EntityTrackingEvents.START_TRACKING.register((entity, viewer) -> {
            if (entity instanceof ServerPlayer body) CompanionName.tracking(body, viewer, true);
        });
        EntityTrackingEvents.STOP_TRACKING.register((entity, viewer) -> {
            if (entity instanceof ServerPlayer body) {
                CompanionName.tracking(body, viewer, false);
                sessions(viewer.level().getServer()).ifPresent(manager -> manager.onStopTracking(body, viewer));
            }
        });
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            // Thorns attributes damage to the wearer even while idle or stopped.
            if (!(entity instanceof ServerPlayer victim) || CarpetBody.fake(victim)
                    || !(source.getEntity() instanceof ServerPlayer attacker) || !CarpetBody.fake(attacker)) return true;
            return sessions(victim.level().getServer()).filter(manager -> manager.isOnlineBody(attacker)).isEmpty();
        });
        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, base, taken, blocked) -> {
            if (entity instanceof ServerPlayer player && !blocked && taken > 0)
                sessions(player.level().getServer()).ifPresent(manager -> manager.onDamage(player));
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer player) {
                SurvivalRestore.onDeath(player);
                sessions(player.level().getServer()).ifPresent(manager -> manager.onDeath(player));
                transition(player, "death");
            }
        });
        ServerPlayerEvents.AFTER_RESPAWN.register((previous, current, alive) -> {
            var server = current.level().getServer();
            var local = LOCAL.get(server);
            if (local != null) local.respawn(previous, current);
            sessions(server).ifPresent(manager -> manager.onOwnerRespawn(previous, current));
        });
        FabricHooks.onTransfer(player -> transition(player, "changed dimension"));
        ServerPlayerEvents.LEAVE.register(player -> {
            SurvivalRestore.onRemoving(player);
            var local = LOCAL.get(player.level().getServer());
            if (local != null) local.transition(player);
            sessions(player.level().getServer()).ifPresent(manager -> manager.onLeave(player));
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            var local = LOCAL.remove(server);
            if (local != null) local.close();
            var loading = LOADING.remove(server);
            if (loading != null) loading.thenAcceptAsync(data -> {
                if (data != null) data.close();
            });
            deactivate(server);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> ready = false);
        PanelServer.init();
    }

    /** A physical client with no reliable host profile must never open the server's provider or registry. */
    public static boolean integrated(MinecraftServer server) {
        return integrated(server.isDedicatedServer(), server.getSingleplayerProfile() != null,
                FabricLoader.getInstance().getEnvironmentType());
    }

    static boolean integrated(boolean dedicated, boolean profile, EnvType environment) {
        return !dedicated && (profile || environment == EnvType.CLIENT);
    }

    private static void transition(ServerPlayer player, String reason) {
        var server = player.level().getServer();
        var local = LOCAL.get(server);
        if (local != null && !reason.equals("changed dimension")) local.transition(player);
        sessions(server).ifPresent(manager -> manager.onTransition(player, reason));
    }

    /** Called before vanilla changes abilities, including two changes between server ticks. */
    public static void changingMode(ServerPlayer player) {
        var server = player.level().getServer();
        if (!server.isSameThread() || server.getPlayerList().getPlayer(player.getUUID()) != player) return;
        sessions(server).ifPresent(manager -> manager.changingMode(player));
    }

    /** Lifecycle cleanup only. On death the captured host connection outlives command eligibility. */
    public static boolean originalHostConnection(ServerPlayer player) {
        var local = LOCAL.get(player.level().getServer());
        return local != null && local.originalConnection(player);
    }

    public static boolean localOwner(ServerPlayer source) {
        if (source == null) return false;
        var local = LOCAL.get(source.level().getServer());
        return local != null && local.owner(source);
    }

    /** Identity checks during death only. Does not grant command or model access. */
    public static boolean localPresent(ServerPlayer source) {
        if (source == null) return false;
        var local = LOCAL.get(source.level().getServer());
        return local != null && local.present(source);
    }

    public static boolean handleLocal(ServerPlayer source, Order order, Consumer<String> accepted,
                                      Consumer<SessionManager> continuation) {
        var local = LOCAL.get(source.level().getServer());
        return local == null || local.handle(source, order, accepted, continuation);
    }

    public static boolean cancelLocalJoin(ServerPlayer source) {
        var local = LOCAL.get(source.level().getServer());
        return local != null && local.cancelJoin(source);
    }

    public static boolean localJoinPending(ServerPlayer source) {
        var local = LOCAL.get(source.level().getServer());
        return local != null && local.joinPending(source);
    }

    public static void beforeLan(MinecraftServer server) {
        var local = LOCAL.get(server);
        if (local != null) local.beforeLan();
    }

    static void onServerTick(MinecraftServer server) {
        if (!server.isSameThread()) throw new IllegalStateException("Server thread required");
        onServerTick();
        var local = LOCAL.get(server);
        if (local != null) local.tick();
        var loading = LOADING.get(server);
        if (loading != null && loading.isDone()) {
            LOADING.remove(server);
            var prepared = loading.getNow(null);
            if (prepared != null) activate(server, prepared);
        }
        // SessionManager advances each actor, then admits a bounded batch of replies for the next tick.
        sessions(server).ifPresent(SessionManager::tick);
    }

    static SessionManager activate(MinecraftServer server, SessionManager.Prepared data) {
        if (sessions(server).isPresent()) throw new IllegalStateException("Already active");
        var manager = data.bind(server, Thread::startVirtualThread);
        ACTIVE.put(server, manager);
        return manager;
    }

    static CompletableFuture<Void> deactivate(MinecraftServer server) {
        if (!server.isSameThread()) throw new IllegalStateException("Server thread required");
        var manager = ACTIVE.remove(server);
        return manager == null ? CompletableFuture.completedFuture(null) : manager.stopAsync();
    }

    public static Optional<SessionManager> sessions(MinecraftServer server) {
        if (!server.isSameThread()) throw new IllegalStateException("Server thread required");
        return Optional.ofNullable(ACTIVE.get(server));
    }

    public static boolean ready() {
        return ready;
    }

    public static void onServerTick() {
        ready = true;
    }
}
