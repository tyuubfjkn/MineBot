package dev.minebot;

import dev.minebot.bot.SessionManager;
import dev.minebot.bot.SurvivalRestore;
import dev.minebot.carpet.CarpetBody;
import dev.minebot.command.AiCommand;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.LoggerFactory;

public final class MineBot implements ModInitializer {
    private static volatile boolean ready;
    private static final Map<MinecraftServer, SessionManager> ACTIVE = new ConcurrentHashMap<>();
    private static final Map<MinecraftServer, CompletableFuture<SessionManager.Prepared>> LOADING = new ConcurrentHashMap<>();

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, context, selection) -> AiCommand.register(dispatcher));
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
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
        ServerTickEvents.START_SERVER_TICK.register(MineBot::onServerTick);
        ServerTickEvents.END_SERVER_TICK.register(server -> sessions(server).ifPresent(SessionManager::endTick));
        ServerChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> sessions(level.getServer())
                .ifPresent(manager -> manager.watch().unload(level, chunk.getPos())));
        ServerLevelEvents.UNLOAD.register((server, level) -> sessions(server)
                .ifPresent(manager -> manager.watch().unload(level, null)));
        EntityTrackingEvents.STOP_TRACKING.register((entity, viewer) -> {
            if (entity instanceof ServerPlayer body)
                sessions(viewer.level().getServer()).ifPresent(manager -> manager.onStopTracking(body, viewer));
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
                sessions(player.level().getServer()).ifPresent(manager -> manager.onTransition(player, "death"));
            }
        });
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, from, to) ->
                sessions(to.getServer()).ifPresent(manager -> manager.onTransition(player, "changed dimension")));
        ServerPlayerEvents.LEAVE.register(player -> {
            SurvivalRestore.onRemoving(player);
            sessions(player.level().getServer()).ifPresent(manager -> manager.onLeave(player));
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            var loading = LOADING.remove(server);
            if (loading != null) loading.thenAcceptAsync(data -> {
                if (data != null) data.close();
            });
            deactivate(server);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> ready = false);
    }

    static void onServerTick(MinecraftServer server) {
        if (!server.isSameThread()) throw new IllegalStateException("Server thread required");
        onServerTick();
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

    static void deactivate(MinecraftServer server) {
        if (!server.isSameThread()) throw new IllegalStateException("Server thread required");
        var manager = ACTIVE.remove(server);
        if (manager != null) manager.stop();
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
