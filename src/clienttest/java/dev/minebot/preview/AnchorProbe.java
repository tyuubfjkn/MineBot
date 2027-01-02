package dev.minebot.preview;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.LevelResource;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** T05. Race two real death callbacks for one charge at normal integrated-server speed. */
public final class AnchorProbe implements ClientModInitializer {
    private static final UUID HOST = UUID.fromString("00000000-0000-4000-8000-000000000971");
    private static final String NAME = "MineBotAnchor";
    private static final boolean REVERSE = Boolean.getBoolean("minebot.anchor.reverse");
    // Default: Atlas vs Nova. Simultaneous: host vs Atlas, Nova stays alive. Reverse swaps callback order.
    private static final boolean SIMULTANEOUS = Boolean.getBoolean("minebot.anchor.simultaneous");
    private static final boolean TIMING = Boolean.getBoolean("minebot.respawnTiming");
    private static final BlockPos POINT = new BlockPos(8, 100, 8);
    private static final ChunkPos CHUNK = new ChunkPos(0, 0);
    private enum Step { TITLE, LOAD, LIMIT, FIRST, SECOND, DONE }
    private record Frame(MinecraftServer server, int online, String result) {}

    private volatile Step step = Step.TITLE;
    private volatile Frame frame;
    private volatile String fault;
    private volatile boolean requestAllowed, requested;
    private Path root, world;
    private String replies = "";
    private long started;

    // Server thread only. JOIN also catches a duplicate replacement within a single tick.
    private final List<ServerPlayer> joins = new ArrayList<>();
    private final List<ServerPlayer> deaths = new ArrayList<>();
    private List<ServerPlayer> expectedDeaths;
    private TicketType ticket;
    private CompletableFuture<?> loading;
    private BlockPos fallback;
    private long killed, firstMs = -1, secondMs = -1;
    private int deathTick, stable, charge = 1;
    private ServerPlayer oldHost, newHost;
    private int respawnTick;
    private LoadedRespawnTiming timing;

    @Override
    public void onInitializeClient() {
        if (!"anchor".equals(System.getProperty("minebot.probe"))) return;
        root = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
        if (!marked()) return;
        started = System.nanoTime();
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) replies += "\n" + message.getString();
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (!handler.player.getUUID().equals(HOST)) joins.add(handler.player);
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer player) deaths.add(player);
        });
        ServerPlayerEvents.AFTER_RESPAWN.register((previous, current, alive) -> {
            if (!SIMULTANEOUS || !previous.getUUID().equals(HOST)) return;
            var server = current.level().getServer();
            var nether = server.getLevel(Level.NETHER);
            if (alive || !requested || previous != oldHost || newHost != null || previous == current
                    || !current.getUUID().equals(HOST) || previous.connection != current.connection
                    || joins.size() != 2 || current.level() != nether || current.blockPosition().distSqr(POINT) > 3
                    || nether.getBlockState(POINT).getValue(RespawnAnchorBlock.CHARGE) != 0) {
                fault = "expected one vanilla host respawn consuming the last charge before Atlas";
                return;
            }
            newHost = current;
            respawnTick = server.getTickCount();
            System.out.println("ANCHOR_PROBE host respawn tick=" + respawnTick + " charge=0 joins=" + joins.size());
        });
        ServerTickEvents.END_SERVER_TICK.register(this::server);
        ClientTickEvents.END_CLIENT_TICK.register(this::client);
    }

    private boolean marked() {
        return Files.isRegularFile(root.resolve(".minebot-probe"), NOFOLLOW_LINKS);
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }

    private void open(Minecraft mc) throws Exception {
        check(!TIMING || !(REVERSE || SIMULTANEOUS), "timing requires the plain anchor case");
        var saves = mc.getLevelSource().getBaseDir().toAbsolutePath().normalize();
        check(marked() && mc.gameDirectory.toPath().toAbsolutePath().normalize().equals(root)
                && mc.level == null && !mc.hasSingleplayerServer() && saves.equals(root.resolve("saves"))
                && saves.toRealPath().equals(root.toRealPath().resolve("saves")), "unexpected instance");
        world = saves.resolve(NAME);
        try (var paths = Files.list(saves)) {
            check(paths.findAny().isEmpty() && Files.notExists(world, NOFOLLOW_LINKS), "empty saves required");
        }
        mc.options.pauseOnLostFocus = false;
        step = Step.LOAD;
        mc.createWorldOpenFlows().createFreshLevel(NAME, ProbeApi.settings(NAME, false),
                new WorldOptions(2604005L, false, false), registries -> registries.lookupOrThrow(Registries.WORLD_PRESET)
                        .getOrThrow(WorldPresets.FLAT).value().createWorldDimensions(), new TitleScreen());
    }

    private void send(Minecraft mc, Step next, String order) {
        started = System.nanoTime();
        step = next;
        System.out.println("ANCHOR_PROBE /minebot " + order);
        mc.getConnection().sendCommand("minebot " + order);
    }

    private void client(Minecraft mc) {
        if (step == Step.DONE) return;
        try {
            if (fault != null) throw new IllegalStateException(fault);
            var f = frame;
            check(System.nanoTime() - started < (f == null ? 180L : 90L) * 1_000_000_000, "timeout " + f + replies);
            if (step == Step.TITLE) {
                if (ProbeApi.screen(mc) instanceof TitleScreen && !ProbeApi.hasOverlay(mc) && mc.isGameLoadFinished())
                    open(mc);
                return;
            }
            if (f == null || mc.player == null || mc.getConnection() == null) return;
            boolean respawning = SIMULTANEOUS && step == Step.SECOND && ProbeApi.screen(mc) instanceof DeathScreen;
            if (!respawning && (mc.player.tickCount < 20 || ProbeApi.screen(mc) != null)) return;
            check(marked() && mc.getSingleplayerServer() == f.server && !f.server.isPublished()
                    && mc.getConnection().getConnection().isMemoryConnection() && mc.player.getUUID().equals(HOST),
                    "unexpected connection");
            if (respawning) {
                if (!requested && requestAllowed && mc.player.isDeadOrDying()) {
                    requested = true;
                    mc.player.respawn();
                }
                return;
            }
            if (step == Step.LOAD && TIMING) send(mc, Step.FIRST, "bot create Atlas");
            else if (step == Step.LOAD) send(mc, Step.LIMIT, "admin limit " + HOST + " 2");
            else if (step == Step.LIMIT && replies.contains("Registered 0 / 2 · Frozen 0"))
                send(mc, Step.FIRST, "bot create Atlas");
            else if (!TIMING && step == Step.FIRST && f.online == 1) send(mc, Step.SECOND, "bot create Nova");
            else if (f.result != null) {
                if (SIMULTANEOUS && (!mc.player.isAlive() || mc.level.dimension() != Level.NETHER)) return;
                step = Step.DONE;
                mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
                check(fault == null && Files.isRegularFile(world.resolve("level.dat"), NOFOLLOW_LINKS),
                        "shutdown failed " + fault);
                if (TIMING) System.out.println("ANCHOR_PROBE_PASS anchor reverse=false " + f.result);
                else System.out.println("ANCHOR_PROBE_PASS anchor " + f.result + " reverse=" + REVERSE);
                mc.stop();
            }
        } catch (Exception failure) {
            System.out.println("ANCHOR_PROBE_FAIL anchor " + step + " reverse=" + REVERSE + " " + failure);
            step = Step.DONE;
            if (frame != null && mc.getSingleplayerServer() == frame.server && mc.level != null)
                mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
            mc.stop();
        }
    }

    private void server(MinecraftServer server) {
        Step current = step;
        if (current == Step.TITLE || current == Step.DONE || fault != null || frame != null && frame.result != null) return;
        try {
            var level = server.overworld();
            check(marked() && server.isSingleplayer() && !server.isPublished() && level.isFlat() && !server.isHardcore()
                    && server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().equals(world)
                    && !server.getWorldData().isAllowCommands() && server.getSingleplayerProfile().id().equals(HOST)
                    && server.getSingleplayerProfile().name().equals("ProbeHost"), "unexpected world or host");
            var players = server.getPlayerList();
            var host = players.getPlayer(HOST);
            if (host == null && killed == 0 && timing == null) return;
            check(host != null && (SIMULTANEOUS && killed != 0 || host.isAlive() && host.level() == level),
                    "host unavailable");
            var clock = server.tickRateManager();
            check(clock.tickrate() == 20 && !clock.isFrozen() && !clock.isSprinting(), "unexpected tick rate");
            int online = players.getPlayers().size() - 1;
            check(online <= (current == Step.SECOND ? 2 : current == Step.FIRST ? 1 : 0), "extra login");
            for (var p : players.getPlayers()) {
                check(p.gameMode() == GameType.SURVIVAL && !players.isOp(p.nameAndId())
                        && players.getPlayer(p.getUUID()) == p && (p == host || p.getUUID().version() == 8),
                        "unexpected player " + p.getUUID());
            }
            String result = null;
            if (TIMING) {
                if (timing == null) timing = new LoadedRespawnTiming();
                result = timing.tick(server, host, joins, deaths);
            } else if (killed != 0) result = SIMULTANEOUS ? observePair(server, host) : observe(server, host);
            else {
                check(deaths.isEmpty() && joins.size() == online, "unexpected death or disconnect");
                if (online == 2) prepare(server, host);
            }
            frame = new Frame(server, online, result);
        } catch (Exception failure) {
            fault = "server tick=" + server.getTickCount() + " joins=" + joins.size() + " charge=" + charge + " " + failure;
        }
    }

    private void prepare(MinecraftServer server, ServerPlayer host) {
        var nether = server.getLevel(Level.NETHER);
        if (loading == null) {
            ticket = new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION);
            loading = nether.getChunkSource().addTicketAndLoadWithRadius(ticket, CHUNK, 2);
            return;
        }
        if (!loading.isDone()) return;
        loading.join();
        if (!nether.areEntitiesActuallyLoadedAndTicking(CHUNK)) return;
        if (fallback == null) {
            // Seal off caves and illuminate the actual stand-up positions even after the charge is gone.
            for (var pos : BlockPos.betweenClosed(POINT.offset(-3, -1, -3), POINT.offset(3, 4, 3))) {
                boolean wall = Math.abs(pos.getX() - POINT.getX()) == 3 || Math.abs(pos.getZ() - POINT.getZ()) == 3;
                var block = pos.getY() < POINT.getY() ? Blocks.GLOWSTONE
                        : wall || pos.getY() == POINT.getY() + 4 ? Blocks.STONE : Blocks.AIR;
                nether.setBlock(pos, block.defaultBlockState(), Block.UPDATE_KNOWN_SHAPE);
            }
            nether.setBlockAndUpdate(POINT, Blocks.RESPAWN_ANCHOR.defaultBlockState()
                    .setValue(RespawnAnchorBlock.CHARGE, 1));
            fallback = host.blockPosition().offset(6, 8, 0);
            for (var pos : BlockPos.betweenClosed(fallback.offset(-1, -1, -1), fallback.offset(1, -1, 1)))
                host.level().setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
            server.setRespawnData(LevelData.RespawnData.of(Level.OVERWORLD, fallback, 0, 0));
            ProbeApi.rules(server).set(GameRules.RESPAWN_RADIUS, 0, server);
            host.setRespawnPosition(new ServerPlayer.RespawnConfig(
                    LevelData.RespawnData.of(Level.NETHER, POINT, 0, 0), false), false);
            return;
        }
        if (nether.getBrightness(LightLayer.BLOCK, POINT.west()) < 14) return;
        for (var bot : joins) {
            check(bot.level() == host.level() && bot.isAlive(), "unexpected initial body");
            if (bot.tickCount < 10 || !bot.connection.hasClientLoaded()) return;
        }
        check(nether.getBlockState(POINT).getValue(RespawnAnchorBlock.CHARGE) == 1, "initial charge");
        if (SIMULTANEOUS) {
            oldHost = host;
            var atlas = joins.getFirst();
            check(atlas.getInventory().isEmpty() && atlas.totalExperience == 0, "unexpected initial possessions");
            ProbeApi.rules(server).set(GameRules.KEEP_INVENTORY, true, server);
            atlas.getInventory().setItem(3, new ItemStack(Items.DIAMOND, 7));
            atlas.giveExperiencePoints(42);
            expectedDeaths = REVERSE ? List.of(atlas, host) : List.of(host, atlas);
        } else expectedDeaths = List.copyOf(REVERSE ? joins.reversed() : joins);
        deathTick = server.getTickCount();
        killed = System.nanoTime();
        for (var bot : expectedDeaths)
            check(bot.hurtServer(bot.level(), bot.level().damageSources().genericKill(), Float.MAX_VALUE), "kill rejected");
        check(joins.size() == 2 && deaths.equals(expectedDeaths) && server.getTickCount() == deathTick,
                "wrong death callbacks");
        if (SIMULTANEOUS) {
            check(!host.isAlive() && nether.getBlockState(POINT).getValue(RespawnAnchorBlock.CHARGE) == 1,
                    "host not dead or premature payment");
            // Settlement must use the death-time rule even across replacement of the owner.
            ProbeApi.rules(server).set(GameRules.KEEP_INVENTORY, false, server);
        }
        System.out.println("ANCHOR_PROBE deaths tick=" + deathTick + " first=" + deaths.getFirst().getUUID()
                + " second=" + deaths.get(1).getUUID() + " charge=1 fallback=" + fallback + " reverse=" + REVERSE
                + " Atlas=" + joins.getFirst().getUUID() + " Nova=" + joins.get(1).getUUID());
    }

    private static void onlyBody(MinecraftServer server, ServerPlayer player) {
        var id = player.getUUID();
        check(player.isAlive() && !player.isRemoved() && !player.hasDisconnected()
                && server.getPlayerList().getPlayer(id) == player, "wrong body " + id);
        for (ServerLevel level : server.getAllLevels())
            check(level.getEntity(id) == (level == player.level() ? player : null), "duplicate or missing entity " + id);
    }

    private String observePair(MinecraftServer server, ServerPlayer host) {
        var atlas = joins.getFirst();
        var nova = joins.get(1);
        var id = atlas.getUUID();
        int tick = server.getTickCount();
        var nether = server.getLevel(Level.NETHER);
        check(deaths.equals(expectedDeaths) && joins.size() <= 3, "duplicate death or login");
        onlyBody(server, nova);
        check(nova.level() == server.overworld(), "live witness changed dimension");
        charge = nether.getBlockState(POINT).getValue(RespawnAnchorBlock.CHARGE);
        if (newHost == null) {
            check(host == oldHost && !host.isAlive() && joins.size() == 2 && charge == 1,
                    "companion revived or spent the charge while the host was dead");
            // Keep a real death screen open long enough to observe removal and expose early retries.
            if (tick - deathTick >= 25 && atlas.isRemoved() && server.getPlayerList().getPlayer(id) == null
                    && server.overworld().getEntityInAnyDimension(id) == null) requestAllowed = true;
            check(tick - deathTick < 400, "no host respawn, removed=" + atlas.isRemoved() + " requested=" + requested);
            return null;
        }
        check(host == newHost && oldHost.isRemoved() && host.connection.player == host
                && host.level() == nether && charge == 0, "lost host replacement or wrong payment");
        onlyBody(server, host);
        if (joins.size() == 2) {
            check(tick - respawnTick < 200, "Atlas death lost after host respawn " + id);
            return null;
        }
        var revived = joins.get(2);
        check(atlas.isRemoved() && revived != atlas && id.equals(revived.getUUID())
                && revived.level() == server.overworld() && revived.blockPosition().equals(fallback),
                "expected Atlas only at world spawn, got " + revived.getUUID() + " " + revived.blockPosition());
        onlyBody(server, revived);
        check(revived.getInventory().countItem(Items.DIAMOND) == 7 && revived.totalExperience == 42
                && nova.getInventory().countItem(Items.DIAMOND) == 0 && host.getInventory().countItem(Items.DIAMOND) == 0
                && server.overworld().getEntitiesOfClass(ItemEntity.class, atlas.getBoundingBox().inflate(64))
                    .stream().noneMatch(item -> item.getItem().is(Items.DIAMOND)), "incorrect death settlement");
        if (stable == 0) System.out.println("ANCHOR_PROBE revived=" + id + " pos=" + revived.blockPosition()
                + " ticksAfterHost=" + (tick - respawnTick) + " charge=" + charge);
        if (++stable < 40) return null;
        nether.getChunkSource().removeTicketWithRadius(ticket, CHUNK, 2);
        return "simultaneous=true first=" + (REVERSE ? "Atlas" : "host") + " nether=" + HOST + " overworld="
                + id + " charge=0 diamonds=7 xp=42 stableTicks=" + stable;
    }

    private String observe(MinecraftServer server, ServerPlayer host) {
        var nether = server.getLevel(Level.NETHER);
        check(joins.size() <= 4 && deaths.size() == 2, "duplicate login or death");
        check(host.getRespawnConfig().respawnData().pos().equals(POINT), "owner anchor lost");
        int remaining = nether.getBlockState(POINT).getValue(RespawnAnchorBlock.CHARGE);
        check(remaining <= charge, "charge increased");
        charge = remaining;
        for (int i = 2; i < joins.size(); i++) {
            var bot = joins.get(i);
            var old = expectedDeaths.get(i - 2);
            var id = old.getUUID();
            check(old.isRemoved() && bot != old && bot.isAlive() && !bot.isRemoved() && id.equals(bot.getUUID())
                    && server.getPlayerList().getPlayer(id) == bot && charge == 0, "wrong replacement " + id);
            for (ServerLevel level : server.getAllLevels())
                check(level.getEntity(id) == (level == bot.level() ? bot : null), "duplicate or missing entity " + id);
            var pos = bot.blockPosition();
            check(i == 2 ? bot.level() == nether && pos.distSqr(POINT) <= 3
                    : bot.level() == host.level() && pos.equals(fallback), "wrong spawn " + id + " " + bot.level() + pos);
            if (i == 2 ? firstMs < 0 : secondMs < 0) {
                long ms = (System.nanoTime() - killed) / 1_000_000;
                if (i == 2) firstMs = ms;
                else secondMs = ms;
                System.out.println("ANCHOR_PROBE revived=" + id + " level=" + bot.level().dimension()
                        + " pos=" + pos + " ticks=" + (server.getTickCount() - deathTick) + " elapsedMs=" + ms);
            }
        }
        if (joins.size() < 4 || ++stable < 40) return null;
        nether.getChunkSource().removeTicketWithRadius(ticket, CHUNK, 2);
        return "nether=" + joins.get(2).getUUID() + " firstMs=" + firstMs + " overworld=" + joins.get(3).getUUID()
                + " secondMs=" + secondMs + " charge=" + charge + " stableTicks=" + stable;
    }
}
