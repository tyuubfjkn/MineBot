package dev.minebot;

import dev.minebot.OverheadTest.Viewer;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.MineBotCommand;
import dev.minebot.metrics.RunStats;
import dev.minebot.model.AgentDecision;
import dev.minebot.model.PlanCodec;
import dev.minebot.model.WorldSummary;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

/** T12/T20. Headless server ticks, real Carpet bodies and a synchronous in-process provider. */
public final class ScaleTest {
    private static final int MAX = 32, WARMUP = 40, SAMPLES = 200;
    private static final String GOAL = "Follow me.";
    private static final String FOLLOW = """
            {"decision":"plan","plans":{"all":[{"action":"follow","target":"owner","count":0}]}}""";
    private static final String CONTINUE = """
            {"decision":"continue"}""";
    private static ScaleTest active;
    private GameTestHelper test;
    private Viewer owner;
    private UUID issuer;
    private BlockPos center;
    private SessionManager manager;
    private List<BotId> roster;
    private int size, calls;
    private long baseline;
    private Mob hostile;

    public static ScaleTest forClient(Object client) {
        return active != null && active.manager.model() == client ? active : null;
    }

    public boolean owns(UUID owner) { return issuer.equals(owner); }

    public CompletableFuture<AgentDecision> decide(UUID owner, WorldSummary input) {
        if (!owns(owner) || !GOAL.equals(input.goal()) || input.actors().size() != size)
            throw new AssertionError("Unexpected model owner, goal or group size");
        boolean running = input.actors().values().stream().allMatch(role -> role.phase().equals("running"));
        calls++;
        return CompletableFuture.completedFuture(new PlanCodec().decision(running ? CONTINUE : FOLLOW,
                input.actors().keySet()));
    }

    @GameTest(environment = "minebot-gametest:scale", maxTicks = 8000)
    public void stagedLoad(GameTestHelper test) throws ReflectiveOperationException {
        this.test = test;
        var server = test.getLevel().getServer();
        if (!"1".equals(System.getenv("MINEBOT_SCALE_TEST"))) {
            log("SKIPPED set MINEBOT_SCALE_TEST=1 to exercise T12/T20");
            test.succeed();
            return;
        }
        test.assertTrue(server instanceof GameTestServer, "Requires an isolated GameTest server");
        // The arena sits above the automatic structure reset. A leftover floor changes the
        // top surface used for world respawns in later batches of this same GameTest save.
        center = test.absolutePos(new BlockPos(16, 110, 16)).immutable();
        var min = center.offset(-14, -1, -5);
        var max = center.offset(14, -1, 17);
        var level = test.getLevel();
        var original = new LinkedHashMap<BlockPos, BlockState>();
        boolean authenticated = server.usesAuthentication();
        boolean whitelisted = server.isUsingWhitelist();
        boolean enforced = server.isEnforceWhitelist();
        Runnable restore = () -> {
            server.setEnforceWhitelist(enforced);
            server.setUsingWhitelist(whitelisted);
            server.setUsesAuthentication(authenticated);
            original.forEach(level::setBlockAndUpdate);
        };
        try {
            for (var pos : BlockPos.betweenClosed(min, max)) {
                original.put(pos.immutable(), level.getBlockState(pos));
                level.setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
            }
            for (int i = -8; i <= 8; i++) {
                var cell = center.offset(i, 0, -4);
                original.put(cell, level.getBlockState(cell));
            }
            server.setUsesAuthentication(true);
            server.setUsingWhitelist(true);
            server.setEnforceWhitelist(true);
            owner = new Viewer(test, center, "ScaleOwner");
            owner.fixture.defer(restore);
        } catch (ReflectiveOperationException | RuntimeException | Error failure) {
            restore.run();
            throw failure;
        }
        issuer = owner.player.getUUID();
        var world = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        var loading = CompletableFuture.supplyAsync(() -> prepare(world));
        owner.fixture.whenActive(test, loading, sessions -> {
            manager = sessions;
            roster = manager.registry().roster(issuer);
            test.assertValueEqual(roster.size(), MAX, "Scale registrations");
            owner.fixture.defer(() -> {
                active = null;
                if (hostile != null) hostile.discard();
            });
            active = this;
            var seq = owner.fixture.loadCourse(test, min, max);
            stage(seq, 0, false, false);
            stage(seq, 1, false, false);
            stage(seq, 2, false, false);
            stage(seq, 2, true, false);
            stage(seq, 2, true, true);
            loadedRespawns(seq);
            stage(seq, 8, true, false);
            stage(seq, MAX, true, false);
            seq.thenExecute(() -> command("bot leave all")).thenWaitUntil(() -> test.assertTrue(roster.stream()
                    .allMatch(id -> manager.state(id) == SessionManager.State.OFFLINE), "Awaiting mass logout"))
                    .thenSucceed();
        });
    }

    private BlockPos start(int index) {
        int col = index % 8;
        return center.offset((col % 2 == 0 ? -1 : 1) * (1 + 2 * (col / 2)), 0, 7 + 2 * (index / 8));
    }

    private SessionManager.Prepared prepare(Path world) {
        try {
            var dir = Files.createDirectory(world.resolve("scale-test"));
            var rows = new StringJoiner(",", "{\"bots\":[", "]}");
            for (int i = 0; i < MAX; i++) {
                var camp = start(i);
                rows.add("""
                        {"world":"%s","id":"00000000-0000-4000-8000-0000000090%02d","owner":"%s",
                         "body":"00000000-0000-8000-8000-0000000090%02d","name":"MB-Scale%02d",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}
                        """.formatted(world.getFileName(), i, issuer, i, i, camp.getX(), camp.getY(), camp.getZ()));
            }
            var config = Files.writeString(dir.resolve("bots.json"), rows.toString());
            Files.writeString(dir.resolve("policy.json"), """
                    {"enableAI":false,"allowedWorlds":["%s"],"allowedRegions":[],"deniedRegions":[]}
                    """.formatted(world.getFileName()));
            return SessionFixture.prepareSession(config, world);
        } catch (IOException failure) {
            throw new AssertionError(failure);
        }
    }

    private void command(String tail) {
        test.assertValueEqual(MineBotCommand.dispatch(owner.player, tail), 1, tail + " · " + owner.message);
    }

    private ServerPlayer body(int i) { return manager.body(roster.get(i)).orElseThrow(); }

    private void resetPositions() {
        owner.player.snapTo(Vec3.atBottomCenterOf(center), 0, 0);
        for (int i = 0; i < size; i++) {
            var bot = body(i);
            bot.snapTo(Vec3.atBottomCenterOf(start(i)), 0, 0);
            bot.setDeltaMovement(Vec3.ZERO);
            bot.setOnGround(true);
        }
    }

    private void stage(GameTestSequence seq, int n, boolean ai, boolean busy) {
        if (n > 0) {
            seq.thenExecute(() -> {
                resetPositions();
                if (n != manager.registry().limit(issuer))
                    owner.fixture.await("Scale limit", manager.changeLimit(issuer, n).toCompletableFuture());
            }).thenWaitUntil(() -> test.assertValueEqual(manager.registry().limit(issuer), n, "Admission limit"))
                    .thenExecute(() -> command("bot join all"))
                    .thenWaitUntil(() -> {
                        for (int i = 0; i < n; i++)
                            test.assertTrue(manager.body(roster.get(i)).isPresent(), "Joining #" + i + " " + owner.message);
                    });
        }
        var trial = new Trial(n, ai, busy);
        seq.thenExecuteAfter(10, trial::begin);
        for (int i = 1; i <= WARMUP + SAMPLES; i++) {
            int tick = i;
            seq.thenExecuteAfter(1, () -> trial.move(tick));
        }
        seq.thenExecute(trial::stop).thenExecuteAfter(1, trial::report);
    }

    private final class Trial {
        private final int n;
        private final boolean ai, busy;
        private final long[] moves;
        private RunStats.Snapshot before, after;
        private long issued, ack, stop, stopped, startTicks;

        Trial(int n, boolean ai, boolean busy) {
            this.n = n;
            this.ai = ai;
            this.busy = busy;
            moves = new long[n];
        }

        void begin() {
            size = n;
            calls = 0;
            resetPositions();
            for (int i = 0; i < n; i++) body(i).getInventory().setItem(8, new ItemStack(Items.STICK, i + 1));
            before = manager.stats().snapshot();
            issued = System.nanoTime();
            if (n > 0) command(ai ? "talk all " + GOAL : "command follow all");
            ack = System.nanoTime() - issued;
            test.assertValueEqual(calls, ai ? 1 : 0, "One initial request for the whole team");
        }

        void move(int tick) {
            if (tick == 3) for (int i = 0; i < n; i++)
                test.assertTrue(manager.task(roster.get(i)).orElseThrow().active().isPresent(),
                        "Missing follow #" + i + " " + owner.message);
            if (tick == WARMUP) startTicks = manager.stats().snapshot().tickNanos().total();
            // Repeat the same 16-block shuttle with and without followers.
            double x = 8 - Math.abs((tick + 40) % 160 - 80) * .2;
            owner.player.snapTo(Vec3.atBottomCenterOf(center).add(x, 0, 0), 0, 0);
            for (int i = 0; i < n; i++) {
                if (moves[i] == 0 && body(i).position().distanceToSqr(Vec3.atBottomCenterOf(start(i))) > .01)
                    moves[i] = System.nanoTime() - issued;
            }
            if (busy) worksite(tick);
        }

        void stop() {
            after = manager.stats().snapshot();
            stop = System.nanoTime();
            if (n > 0) command("command stop all");
            stopped = System.nanoTime() - stop;
        }

        void report() {
            for (int i = 0; i < n; i++) {
                var bot = body(i);
                var slot = manager.task(roster.get(i)).orElseThrow();
                test.assertTrue(bot.zza == 0 && bot.xxa == 0 && !bot.isJumping() && slot.active().isEmpty()
                        && slot.pending().isEmpty() && manager.agents().status(roster.get(i)).isEmpty(),
                        "Input or decision survived stop #" + i);
                test.assertValueEqual(bot.getInventory().countItem(Items.STICK), i + 1, "Changed cargo #" + i);
            }
            long verified = System.nanoTime() - stop;
            var ticks = after.tickNanos();
            test.assertValueEqual(ticks.total() - startTicks, (long) SAMPLES, "Server tick samples");
            long p95 = p95(Arrays.copyOfRange(ticks.values(), ticks.values().length - SAMPLES, ticks.values().length));
            if (n == 0) baseline = p95;
            var moved = Arrays.stream(moves).filter(v -> v > 0).toArray();
            test.assertValueEqual(moved.length, n, "Companions with visible follow movement");
            // At most six event flushes over 240 ticks, plus the initial and periodic decision.
            if (busy) test.assertTrue(calls >= 3 && calls <= 8, "Event burst ignored or not coalesced: " + calls);
            test.assertValueEqual(after.requests().attempts() - before.requests().attempts(), (long) calls, "Calls");
            test.assertValueEqual(after.transports().attempts(), 0L, "Unexpected HTTP");
            test.assertValueEqual(after.modelNanos().total() - before.modelNanos().total(), ai ? 1L : 0L, "Replies");
            var reply = after.modelNanos().values();
            log("online=%d mode=%s ticks=%d tickP95Ms=%s deltaP95Ms=%s decisions=%d receiptMs=%s "
                            + "mockReplyMs=%s moved=%d firstMoveMs=%s actorMoveP95Ms=%s stopDispatchMs=%s stopCheck1TickMs=%s",
                    n, busy ? "busy" : ai ? "ai" : n == 0 ? "baseline" : "fixed", SAMPLES, ms(p95),
                    ms(p95 - baseline), calls, n == 0 ? "na" : ms(ack), ai ? ms(reply[reply.length - 1]) : "na",
                    moved.length, n == 0 ? "na" : ms(Arrays.stream(moved).min().orElseThrow()),
                    n == 0 ? "na" : ms(p95(moved)), n == 0 ? "na" : ms(stopped), n == 0 ? "na" : ms(verified));
            for (int i = 0; i < n; i++) body(i).getInventory().setItem(8, ItemStack.EMPTY);
        }
    }

    private void worksite(int tick) {
        if (tick % 4 == 0) {
            for (int i = -8; i <= 8; i++) test.getLevel().setBlockAndUpdate(center.offset(i, 0, -4),
                    (tick % 8 == 0 ? Blocks.AIR : Blocks.STONE).defaultBlockState());
            // Follow has no work target. Also replay site notifications into the real scheduler.
            for (int i = 0; i < size; i++)
                manager.agents().event(roster.get(i), WorldSummary.Event.TARGET_CHANGED);
        }
        if (tick % 40 == 10) {
            var pos = owner.player.blockPosition().north(2);
            hostile = test.spawnWithNoFreeWill(GameTestApi.zombie(), pos.subtract(test.absolutePos(BlockPos.ZERO)));
        } else if (tick % 40 == 30) {
            hostile.discard();
            hostile = null;
        }
    }

    private void loadedRespawns(GameTestSequence seq) {
        var point = center.east(11);
        var times = new long[20];
        seq.thenExecute(() -> {
            resetPositions();
            owner.player.setRespawnPosition(new ServerPlayer.RespawnConfig(
                    LevelData.RespawnData.of(test.getLevel().dimension(), point, 0, 0), true), false);
        });
        for (int i = 0; i < times.length; i++) {
            int sample = i;
            seq.thenExecuteAfter(4, () -> {
                var bot = body(0);
                bot.snapTo(Vec3.atBottomCenterOf(start(0)), 0, 0);
                GameTestApi.clearInvulnerability(bot);
                times[sample] = System.nanoTime();
                test.assertTrue(bot.hurtServer(bot.level(), bot.damageSources().genericKill(), Float.MAX_VALUE),
                        "Scale lethal damage rejected");
            }).thenWaitUntil(() -> test.assertTrue(manager.body(roster.getFirst())
                    .filter(bot -> bot.isAlive() && bot.blockPosition().equals(point)).isPresent(),
                    "Loaded respawn #" + sample + " " + owner.message))
                    .thenExecute(() -> times[sample] = System.nanoTime() - times[sample]);
        }
        seq.thenExecute(() -> log("loadedRespawns=%d respawnP95Ms=%s respawnMaxMs=%s within1s=%d",
                times.length, ms(p95(times)), ms(Arrays.stream(times).max().orElseThrow()),
                Arrays.stream(times).filter(n -> n <= 1_000_000_000L).count()));
    }

    private static long p95(long[] values) {
        Arrays.sort(values);
        return values[(95 * values.length - 1) / 100];
    }

    private static String ms(long nanos) { return String.format(Locale.ROOT, "%.3f", nanos / 1_000_000d); }

    private static void log(String format, Object... args) {
        LoggerFactory.getLogger(ScaleTest.class).info("MBScale {}", String.format(Locale.ROOT, format, args));
    }
}
