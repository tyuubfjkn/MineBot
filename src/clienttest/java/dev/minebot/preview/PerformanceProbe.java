package dev.minebot.preview;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

/** Disposable integrated client only. Compare zero and two followers using the same world and route. */
public final class PerformanceProbe implements ClientModInitializer {
    private static final String NAME = "MineBotPerformance";
    private static final int WARMUP = 200, SAMPLES = 600;
    private enum Phase { START, LIMIT, BASELINE, FIRST, SECOND, FOLLOW, STOP }
    private Path root, world;
    private long started;
    private boolean ended;
    private volatile MinecraftServer target;
    private volatile boolean limitSaved;
    private volatile String result;
    private volatile Frames recording;

    // Server-thread state. Only the recording window crosses into HUD extraction.
    private Phase phase = Phase.START;
    private ServerPlayer host;
    private List<ServerPlayer> bots = List.of();
    private final Vec3[] previous = new Vec3[2];
    private final double[] travel = new double[2];
    private final double[] measuredTravel = new double[2];
    private Vec3 origin;
    private int age, offset;
    private long issued, moved, baselineTick, baselineFrame;

    private static final class Frames {
        private final ArrayList<Long> samples = new ArrayList<>(2000);
        private long last;

        synchronized void record() {
            var now = System.nanoTime();
            if (last != 0) samples.add(now - last);
            last = now;
        }

        synchronized long[] copy() { return samples.stream().mapToLong(Long::longValue).toArray(); }
    }

    @Override public void onInitializeClient() {
        if (!"perf".equals(System.getProperty("minebot.probe"))) return;
        root = FabricLoader.getInstance().getGameDir().toAbsolutePath().normalize();
        if (!marked()) return;
        started = System.nanoTime();
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("minebot-preview-probe", "frames"), this::frame);
        ClientTickEvents.END_CLIENT_TICK.register(this::client);
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (target != null && !overlay && message.getString().contains("Registered 0 / 2")) limitSaved = true;
        });
        ServerTickEvents.END_SERVER_TICK.register(this::server);
    }

    // HUD callbacks take either a graphics extractor or a graphics context and delta tracker.
    private void frame(Object graphics, Object delta) { frame(graphics); }
    private void frame(Object graphics) {
        var current = recording;
        if (current != null) current.record();
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new IllegalStateException(message);
    }

    private boolean marked() {
        return Files.isRegularFile(root.resolve(".minebot-probe"), LinkOption.NOFOLLOW_LINKS);
    }

    private void create(Minecraft mc) throws IOException {
        var saves = mc.getLevelSource().getBaseDir().toAbsolutePath().normalize();
        check(marked() && FabricLoader.getInstance().isModLoaded("minebot")
                && mc.gameDirectory.toPath().toAbsolutePath().normalize().equals(root)
                && mc.level == null && !mc.hasSingleplayerServer() && saves.equals(root.resolve("saves"))
                && saves.toRealPath().equals(root.toRealPath().resolve("saves")), "unexpected game directory");
        try (var entries = Files.list(saves)) {
            check(entries.findAny().isEmpty(), "empty disposable saves directory required");
        }
        world = saves.resolve(NAME);
        check(Files.notExists(world, LinkOption.NOFOLLOW_LINKS), "fresh world required");
        mc.options.pauseOnLostFocus = false;
        mc.options.enableVsync().set(false);
        mc.options.framerateLimit().set(60);
        // The second 30-second sample starts after vanilla's one-minute idle threshold.
        // A synthetic host has no keyboard/mouse input, so the default would cap only that run.
        mc.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
        mc.options.renderDistance().set(4);
        mc.options.simulationDistance().set(5);
        mc.createWorldOpenFlows().createFreshLevel(NAME, ProbeApi.settings(NAME, false),
                new WorldOptions(2604001L, false, false), registries -> registries.lookupOrThrow(Registries.WORLD_PRESET)
                        .getOrThrow(WorldPresets.FLAT).value().createWorldDimensions(), new TitleScreen());
    }

    private void client(Minecraft mc) {
        if (ended) return;
        try {
            if (result == null) {
                check(System.nanoTime() - started < 300_000_000_000L, "client timeout");
                if (world == null) {
                    if (ProbeApi.screen(mc) instanceof TitleScreen && !ProbeApi.hasOverlay(mc) && mc.isGameLoadFinished())
                        create(mc);
                    return;
                }
                if (target == null && (mc.player == null || mc.player.tickCount < 20 || ProbeApi.screen(mc) != null))
                    return;
                var local = mc.getSingleplayerServer();
                check(marked() && local != null && !local.isPublished() && mc.getConnection() != null
                        && mc.getConnection().getConnection().isMemoryConnection() && (target == null || target == local),
                        "unexpected connection");
                if (target == null) {
                    check(world.toRealPath().equals(root.toRealPath().resolve("saves").resolve(NAME)), "unexpected path");
                    System.out.printf(Locale.ROOT, "PERF_PROBE window=%dx%d fpsLimit=%d view=%d simulation=%d cpus=%d%n",
                            mc.getWindow().getWidth(), mc.getWindow().getHeight(), mc.options.framerateLimit().get(),
                            mc.options.renderDistance().get(), mc.options.simulationDistance().get(),
                            Runtime.getRuntime().availableProcessors());
                    target = local;
                }
                check(ProbeApi.screen(mc) == null && !ProbeApi.hasOverlay(mc), "client view interrupted");
                if (recording != null)
                    check(mc.getFramerateLimitTracker().getFramerateLimit() == 60, "frame cap changed during sample");
                return;
            }
        } catch (Exception failure) {
            result = failure.toString();
        }
        ended = true;
        if (target != null && mc.getSingleplayerServer() == target && mc.level != null)
            mc.disconnectFromWorld(ClientLevel.DEFAULT_QUIT_MESSAGE);
        System.out.println(result.isEmpty() ? "PERF_PROBE_PASS perf" : "PERF_PROBE_FAIL perf " + result);
        mc.stop();
    }

    private void command(String tail) {
        host.connection.handleChatCommand(new ServerboundChatCommandPacket("minebot " + tail));
    }

    private void next(Phase step) {
        System.out.println("PERF_PROBE phase=" + step + " tick=" + target.getTickCount());
        phase = step;
        age = 0;
    }

    private void server(MinecraftServer server) {
        if (server != target || result != null) return;
        try {
            var players = server.getPlayerList();
            check(server.isSameThread() && server.isSingleplayer() && !server.isPublished()
                    && server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().equals(world)
                    && server.overworld().isFlat() && !server.getWorldData().isAllowCommands(), "unexpected world");
            if (host == null) {
                check(marked() && players.getPlayers().size() == 1, "unexpected initial roster");
                host = players.getPlayers().getFirst();
            }
            check(players.getPlayer(host.getUUID()) == host && server.isSingleplayerOwner(host.nameAndId())
                    && host.level() == server.overworld() && host.gameMode() == GameType.SURVIVAL
                    && !players.isOp(host.nameAndId()) && players.getPlayers().size() <= 3, "unexpected host or guest");
            check(++age <= WARMUP + SAMPLES, "stage timeout");
            switch (phase) {
                case START -> {
                    if (!host.onGround()) return;
                    server.setDifficulty(Difficulty.PEACEFUL, true);
                    ProbeApi.rules(server).set(GameRules.SPAWN_MOBS, false, server);
                    origin = Vec3.atBottomCenterOf(host.blockPosition());
                    command("admin limit " + host.getUUID() + " 2");
                    next(Phase.LIMIT);
                }
                case LIMIT -> {
                    if (limitSaved) begin(Phase.BASELINE);
                }
                case BASELINE, FOLLOW -> route();
                case FIRST -> {
                    if (players.getPlayers().size() != 2) return;
                    command("bot create Nova");
                    next(Phase.SECOND);
                }
                case SECOND -> {
                    if (players.getPlayers().size() != 3 || players.getPlayers().stream().anyMatch(p -> p.tickCount < 10))
                        return;
                    bots = players.getPlayers().stream().filter(p -> p != host).toList();
                    for (var bot : bots)
                        check(bot.getUUID().version() == 8 && bot.gameMode() == GameType.SURVIVAL
                                && !players.isOp(bot.nameAndId()), "unexpected companion");
                    begin(Phase.FOLLOW);
                }
                case STOP -> {
                    for (var bot : bots) check(bot.zza == 0 && bot.xxa == 0 && !bot.isJumping(), "stop failed");
                    checkTasks(false);
                    result = "";
                }
            }
        } catch (Exception failure) {
            result = phase + " tick=" + age + " " + failure;
        }
    }

    private void begin(Phase stage) {
        next(stage);
        if (stage == Phase.FOLLOW) {
            for (int i = 0; i < bots.size(); i++) previous[i] = bots.get(i).position();
            issued = System.nanoTime();
            command("command follow all");
        }
        corner(0);
    }

    private void corner(int step) {
        int index = step % 4;
        host.teleportTo(origin.x + (index < 2 ? 11 : 0), origin.y,
                origin.z + (index == 1 || index == 2 ? 11 : 0));
    }

    private void route() throws ReflectiveOperationException {
        var players = target.getPlayerList();
        check(!target.isPaused() && players.getPlayers().size() == bots.size() + 1, "paused or changed roster");
        for (int i = 0; i < bots.size(); i++) {
            var bot = bots.get(i);
            check(players.getPlayer(bot.getUUID()) == bot && bot.isAlive(), "lost follower");
            double distance = previous[i].distanceTo(bot.position());
            travel[i] += distance;
            previous[i] = bot.position();
            if (moved == 0 && travel[i] > .1) moved = System.nanoTime() - issued;
            // The first measured interval starts at the end of the last warm-up tick.
            if (age > WARMUP) measuredTravel[i] += distance;
        }
        if (age == WARMUP) {
            if (!bots.isEmpty()) checkTasks(true);
            offset = ticks().length;
            recording = new Frames();
        }
        if (age < WARMUP + SAMPLES) {
            if (age % 100 == 0) corner(age / 100);
            return;
        }
        var completed = recording;
        recording = null;
        var frames = completed.copy();
        var ticks = ticks();
        check(ticks.length - offset == SAMPLES && frames.length >= 100, "missing tick or HUD intervals");
        long tick = p95(Arrays.copyOfRange(ticks, offset, ticks.length));
        long frame = p95(frames);
        if (bots.isEmpty()) {
            baselineTick = tick;
            baselineFrame = frame;
        } else {
            checkTasks(true);
            check(moved > 0 && measuredTravel[0] > 11 && measuredTravel[1] > 11,
                    "insufficient movement during sample, measuredTravel=" + Arrays.toString(measuredTravel));
        }
        var runtime = Runtime.getRuntime();
        System.out.printf(Locale.ROOT, "PERF_PROBE online=%d warmup=%d ticks=%d frames=%d fpsLimit=60 idle=minimized tickP95Ms=%.4f "
                        + "frameP95Ms=%.4f tickDeltaMs=%.4f frameDeltaPct=%.3f firstMoveMs=%s "
                        + "measuredTravel=%.2f,%.2f heapMiB=%d model=off requests=0%n",
                bots.size(), WARMUP, SAMPLES, frames.length, tick / 1e6, frame / 1e6,
                (tick - baselineTick) / 1e6, (frame - baselineFrame) * 100d / baselineFrame,
                moved == 0 ? "na" : String.format(Locale.ROOT, "%.3f", moved / 1e6), measuredTravel[0], measuredTravel[1],
                (runtime.totalMemory() - runtime.freeMemory()) >> 20);
        if (bots.isEmpty()) {
            command("bot create Atlas");
            next(Phase.FIRST);
        } else {
            command("command stop all");
            next(Phase.STOP);
        }
    }

    private static long p95(long[] values) {
        Arrays.sort(values);
        return values[(95 * values.length - 1) / 100];
    }

    // The probe JAR has no compile dependency on MineBot. Read its public counters only at stage boundaries.
    private Object sessions() throws ReflectiveOperationException {
        return ((Optional<?>) Class.forName("dev.minebot.MineBot").getMethod("sessions", MinecraftServer.class)
                .invoke(null, target)).orElseThrow();
    }

    private static Object read(Object object, String field) throws ReflectiveOperationException {
        return object.getClass().getMethod(field).invoke(object);
    }

    private long[] ticks() throws ReflectiveOperationException {
        var manager = sessions();
        var status = manager.getClass().getMethod("modelStatus", ServerPlayer.class).invoke(manager, host);
        check(status.toString().startsWith("Off"), "model enabled");
        var snapshot = read(read(manager, "stats"), "snapshot");
        for (var field : List.of("requests", "transports"))
            check((long) read(read(snapshot, field), "attempts") == 0, "unexpected " + field);
        return (long[]) read(read(snapshot, "tickNanos"), "values");
    }

    private void checkTasks(boolean following) throws ReflectiveOperationException {
        var manager = sessions();
        var registry = read(manager, "registry");
        var ids = (List<?>) registry.getClass().getMethod("roster", java.util.UUID.class).invoke(registry, host.getUUID());
        check(ids.size() == 2, "missing registration");
        for (var id : ids) {
            var slot = ((Optional<?>) manager.getClass().getMethod("task", id.getClass()).invoke(manager, id)).orElseThrow();
            var plan = (List<?>) read(slot, "plan");
            check(following ? plan.size() == 1 && read(plan.getFirst(), "action").equals("follow")
                    : plan.isEmpty() && read(slot, "status").equals("stopped"), "wrong task " + read(slot, "status"));
        }
    }
}
