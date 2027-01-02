package dev.minebot;

import dev.minebot.OverheadTest.Viewer;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.MineBotCommand;
import dev.minebot.model.AgentDecision;
import dev.minebot.model.PlanCodec;
import dev.minebot.model.WorldSummary;
import dev.minebot.task.Outcome.State;
import dev.minebot.task.TaskSlot;
import dev.minebot.task.Ticket;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Set;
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
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

/** T06/T08/T10. Two valid edges, one original sight line and exactly three permitted cells per lane. */
public final class AgentWorldTest {
    private final BotId ID = new BotId(UUID.randomUUID());
    private final String name = RestoreTest.botName(ID);
    private static final String GOAL = "Bridge three blocks";
    private static final String HOLD = """
            {"decision":"plan","plans":{"b1":[{"action":"hold","target":"self","count":1},
                                              {"action":"hold","target":"self","count":1}]}}""";
    private static final String BUILD = """
            {"decision":"plan","total":3,"plans":{"b1":[{"action":"hold","target":"self","count":1},
                                              {"action":"bridge","target":"edge_A","count":3}]}}""";
    private static AgentWorldTest active;
    private GameTestHelper test;
    private Viewer owner;
    private SessionManager manager;
    private TaskSlot slot;
    private ServerPlayer bot;
    private BlockPos lip, other;
    private CompletableFuture<AgentDecision> pending;
    private WorldSummary.Role role;
    private int calls, initial;
    private long priorOrders;
    private Ticket mining;
    private Mob threat;
    private boolean passed;

    public static AgentWorldTest forClient(Object client) {
        return active != null && active.manager.model() == client ? active : null;
    }

    public boolean owns(UUID id) { return owner.player.getUUID().equals(id); }

    public CompletableFuture<AgentDecision> decide(UUID issuer, WorldSummary summary) {
        if (!owns(issuer) || !summary.actors().keySet().equals(Set.of("b1")))
            throw new AssertionError("Unexpected owner or recipients");
        if (pending != null && !pending.isDone()) throw new AssertionError("Overlapping decisions");
        calls++;
        role = summary.actors().get("b1");
        if (role.phase().equals("running") && summary.goal().equals(GOAL))
            return CompletableFuture.completedFuture(decode("{\"decision\":\"continue\"}"));
        pending = new CompletableFuture<>();
        return pending;
    }

    private static AgentDecision decode(String choice) {
        return new PlanCodec().decision(choice, Set.of("b1"));
    }

    @GameTest(environment = "minebot-gametest:agent_world", maxTicks = 2000)
    public void originalBridgeOnly(GameTestHelper test) throws ReflectiveOperationException {
        // Fabric reuses the entrypoint. Keep counters, pending decisions and identity per invocation.
        new AgentWorldTest().run(test);
    }

    private void run(GameTestHelper test) throws ReflectiveOperationException {
        this.test = test;
        var server = test.getLevel().getServer();
        test.assertTrue(server instanceof GameTestServer, "Requires an isolated GameTest server");
        lip = test.absolutePos(new BlockPos(8, 82, 3)).immutable();
        other = lip.south(3);
        var camp = lip.west(6).above();
        var min = camp.below().north(2);
        var max = other.south(2);
        // The pad and the bridge are above the empty structure, outside GameTest's automatic reset.
        var level = test.getLevel();
        var original = new LinkedHashMap<BlockPos, BlockState>();
        Runnable restore = () -> original.forEach(level::setBlockAndUpdate);
        try {
            for (var pos : BlockPos.betweenClosed(min, max)) {
                original.put(pos.immutable(), level.getBlockState(pos));
                level.setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
            }
            for (int i = 1; i <= 3; i++) {
                var cell = lip.east(i);
                original.put(cell, level.getBlockState(cell));
            }
            owner = RestoreTest.authenticatedViewer(test, camp.east(4), "Surveyor");
            owner.fixture.defer(restore);
        } catch (ReflectiveOperationException | RuntimeException | Error failure) {
            restore.run();
            throw failure;
        }
        var issuer = owner.player.getUUID();
        var world = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        var loaded = CompletableFuture.supplyAsync(() -> prepare(world, issuer, camp, lip, other.east(3).above(2)));
        owner.fixture.whenActive(test, loaded, sessions -> {
            manager = sessions;
            owner.fixture.defer(() -> {
                active = null;
                if (!passed) org.slf4j.LoggerFactory.getLogger(AgentWorldTest.class).warn(
                        "AgentWorld incomplete: calls={} role={} slot={} notices={}",
                        calls, role, slot == null ? "joining" : slot.status(), owner.literals);
            });
            active = this;
            var seq = owner.fixture.loadCourse(test, min, max.east(5));
            seq.thenExecuteAfter(1, () -> owner.fixture.joinActive(ID))
                    .thenWaitUntil(() -> test.assertTrue(manager.body(ID).isPresent(), "Joining"))
                    .thenExecuteAfter(3, () -> {
                        bot = manager.body(ID).orElseThrow();
                        slot = manager.task(ID).orElseThrow();
                        bot.snapTo(Vec3.atBottomCenterOf(lip.above()), 0, 0);
                        bot.setOnGround(true);
                        bot.setDeltaMovement(Vec3.ZERO);
                        bot.getInventory().clearContent();
                        bot.getInventory().setItem(0, new ItemStack(Items.COBBLESTONE, 5));
                    });
            dialogue(seq);
            refused(seq);
            hostile(seq);
            fixedOrders(seq);
            complete(seq);
            seq.thenExecute(() -> {
                var stats = manager.stats().snapshot();
                test.assertValueEqual(stats.requests().attempts(), (long) calls, "Decision accounting");
                test.assertValueEqual(stats.requests().pending(), 0L, "Pending requests");
                test.assertValueEqual(stats.transports().attempts(), 0L, "Unexpected HTTP");
                test.assertValueEqual(stats.orders().attempts() - priorOrders, 2L, "Only the two safe plans may start");
                test.assertValueEqual(stats.orders().successes(), 2L, "Both safe plans completed");
                passed = true;
            }).thenSucceed();
        });
    }

    private SessionManager.Prepared prepare(Path world, UUID issuer, BlockPos camp, BlockPos min, BlockPos max) {
        try {
            var dir = Files.createTempDirectory(world, "agent-world-test-");
            var key = world.getFileName();
            var config = Files.writeString(dir.resolve("bots.json"),
                    "{\"bots\":[" + RestoreTest.registration(ID, world, issuer, camp) + "]}");
            Files.writeString(dir.resolve("policy.json"), """
                    {"enableAI":false,"allowedWorlds":["%s"],
                     "allowedRegions":[{"world":"%s","dimension":"minecraft:overworld",
                     "min":[%d,%d,%d],"max":[%d,%d,%d]}],"deniedRegions":[]}
                    """.formatted(key, key, min.getX(), min.getY(), min.getZ(), max.getX(), max.getY(), max.getZ()));
            return SessionFixture.prepareSession(config, world);
        } catch (IOException ex) {
            throw new AssertionError(ex);
        }
    }

    private void command(String tail) {
        test.getLevel().getServer().getCommands().performPrefixedCommand(
                owner.player.createCommandSourceStack(), "/minebot " + tail);
    }

    private void fixedOnce(String tail) {
        long before = manager.stats().snapshot().commands();
        command(tail);
        test.assertValueEqual(manager.stats().snapshot().commands() - before, 1L, tail);
    }

    private void point(BlockPos edge) {
        owner.player.snapTo(Vec3.atBottomCenterOf(edge.above()).add(-2.25, 0, 0), -90, 36);
    }

    private void begin(String goal) {
        point(lip);
        owner.literals.clear();
        initial = calls + 1;
        command("talk " + name + " " + goal);
        test.assertValueEqual(calls, initial, owner.message);
        test.assertTrue(role.phase().equals("idle") && role.actor().bridge() == 3
                && role.actor().cobblestone() == 5, "Missing edge or stock " + role);
        test.assertTrue(owner.message.contains("Received") && slot.active().isEmpty(), owner.message);
        point(other);
    }

    private void check(int placed) {
        test.assertValueEqual(bot.getInventory().countItem(Items.COBBLESTONE), 5 - placed, "Survival inventory");
        for (int i = 1; i <= 5; i++) {
            var cell = bot.level().getBlockState(lip.east(i));
            test.assertTrue(i <= placed ? cell.is(Blocks.COBBLESTONE) : cell.isAir(), "Original lane " + i);
            test.assertTrue(bot.level().getBlockState(other.east(i)).isAir(), "Reacquired the second edge");
        }
    }

    private void idle() {
        check(0);
        test.assertValueEqual(calls, initial, "Repeated a decision");
        test.assertTrue(slot.active().isEmpty() && slot.pending().isEmpty() && manager.agents().status(ID).isEmpty(),
                slot.status() + manager.agents().status(ID));
    }

    private Mob zombie() {
        // On 26.4 relativePos adds a 180-degree rotation. Supply the actual course coordinates.
        var mob = test.spawnWithNoFreeWill(GameTestApi.zombie(), 5, 83, 1);
        owner.fixture.defer(mob::discard);
        mob.setTarget(bot);
        test.assertTrue(mob.distanceToSqr(bot) <= 16 && mob.isAlive() && bot.hasLineOfSight(mob),
                "Expected visible zombie near the edge, relative offset " + mob.position().subtract(bot.position()));
        return mob;
    }

    private void dialogue(GameTestSequence seq) {
        seq.thenExecute(() -> {
            var mob = zombie();
            begin(GOAL);
            test.assertTrue(role.actor().dangers().contains(WorldSummary.Event.HOSTILE_NEARBY), "Missing hostile");
            mob.discard();
            test.assertTrue(pending.complete(decode("{\"decision\":\"reply\",\"message\":\"Zombie nearby.\"}")), "Reply");
        }).thenExecuteAfter(210, () -> {
            idle();
            test.assertTrue(owner.literals.stream().anyMatch(line -> line.contains("Zombie nearby.")), owner.message);
            begin(GOAL);
            test.assertFalse(role.actor().dangers().contains(WorldSummary.Event.HOSTILE_NEARBY), "Stale hostile");
            bot.getInventory().setItem(0, ItemStack.EMPTY);
            command("command bridge " + name + " 3");
            test.assertTrue(owner.message.contains("cobblestone") && slot.active().isEmpty() && !pending.isDone(),
                    "Missing stock displaced a pending AI request: " + owner.message);
            bot.getInventory().setItem(0, new ItemStack(Items.COBBLESTONE, 5));
            test.assertTrue(pending.complete(decode("{\"decision\":\"ask\",\"message\":\"Build here?\"}")), "Ask");
        }).thenExecuteAfter(210, () -> {
            check(0);
            test.assertValueEqual(calls, initial, "Polled while awaiting clarification");
            test.assertTrue(manager.agents().status(ID).contains("clarification"), owner.message);
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume " + name), 0, "Pending AI question");
            test.assertTrue(manager.agents().status(ID).contains("clarification"), owner.message);
            test.assertValueEqual(calls, initial, "Resume requested another decision");
            command("talk " + name + " 等一下");
            idle();
        });
    }

    private void refused(GameTestSequence seq) {
        seq.thenExecute(() -> begin(GOAL)).thenExecuteAfter(60, () -> {
            command("talk " + name + " 停");
            test.assertTrue(pending.isCancelled() && !pending.complete(decode(BUILD)), "Stop left a live decision");
        }).thenExecuteAfter(30, this::idle);
        seq.thenExecute(() -> begin(GOAL)).thenExecuteAfter(160, () -> {
            test.assertTrue(bot.level().removeBlock(lip, false), "Cannot replace support");
            bot.level().setBlockAndUpdate(lip, Blocks.STONE.defaultBlockState());
            test.assertTrue(pending.complete(decode(BUILD)), "Missing delayed decision");
        }).thenExecuteAfter(30, () -> {
            idle();
            test.assertTrue(owner.literals.stream().anyMatch(line -> line.contains("target")), owner.message);
        });
        seq.thenExecute(() -> {
            begin("搭五格桥");
            test.assertValueEqual(role.remaining(), 5, "Expected five requested cells");
            test.assertTrue(pending.complete(decode(BUILD.replace("3", "5"))), "Outside permitted area");
        }).thenExecuteAfter(30, () -> {
            idle();
            test.assertTrue(owner.literals.stream().anyMatch(line -> line.contains("work area")), owner.message);
        });
        seq.thenExecute(() -> {
            begin(GOAL);
            owner.player.snapTo(Vec3.atBottomCenterOf(lip.east(2).above()), 0, 0);
            owner.player.setOnGround(true);
            test.assertTrue(pending.complete(decode(BUILD)), "Occupied destination");
        }).thenExecuteAfter(2, () -> {
            point(other);
            idle();
            test.assertTrue(owner.literals.stream().anyMatch(line -> line.contains("target")), owner.message);
        });
    }

    private void hostile(GameTestSequence seq) {
        seq.thenExecute(() -> {
            begin(GOAL);
            threat = zombie();
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(threat.isAlive() && bot.hasLineOfSight(threat), "Expected a visible zombie");
            test.assertTrue(pending.complete(decode(BUILD)), "Missing delayed construction response");
        }).thenExecuteAfter(60, () -> {
            test.assertTrue(threat.isAlive() && bot.hasLineOfSight(threat), "Lost the visible zombie");
            check(0);
            test.assertValueEqual(manager.stats().snapshot().orders().attempts(), 0L, "Unsafe plan installed");
            int before = calls;
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "help admin"), 1, "Admin help missing");
            test.assertTrue(owner.message.contains("admin limit"), "No syntax for restricted operations");
            for (var denied : new String[]{"admin limit", "admin limit Surveyor 2", "limit Surveyor 2"}) {
                test.assertValueEqual(MineBotCommand.dispatch(owner.player, denied), 0, "Non-admin used " + denied);
                test.assertFalse(owner.message.contains("New syntax"), "Denied alias consumed the hint");
            }
            fixedOnce("limit");
            test.assertTrue(owner.message.contains("Registered 1 / 1") && owner.message.contains("/minebot bot status"),
                    "Personal quota query lost its permitted replacement: " + owner.message);
            fixedOnce("limit");
            test.assertFalse(owner.message.contains("New syntax"), "Repeated migration hint");
            for (boolean grouped : new boolean[]{true, false}) {
                String prefix = grouped ? "command " : "";
                for (String action : new String[]{"retreat", "follow"}) {
                    fixedOnce(prefix + action + " " + name);
                    test.assertTrue(slot.active().isPresent() && slot.plan().getFirst().action().equals(action), owner.message);
                }
                fixedOnce((grouped ? "bot status " : "status ") + name);
                fixedOnce(prefix + "stop all");
                test.assertTrue(slot.active().isEmpty() && manager.agents().status(ID).isEmpty(), slot.status());
            }
            for (String tail : new String[]{"command talk " + name + " " + GOAL, "bot follow " + name,
                    "command mine " + name + " iron 99", "talk " + name + " token=example"})
                test.assertValueEqual(MineBotCommand.dispatch(owner.player, tail), 0, tail);
            test.assertTrue(slot.active().isEmpty() && slot.pending().isEmpty(), slot.status());
            test.assertValueEqual(calls, before, "Fixed commands called the model");
            threat.discard();
        });
    }

    private void mine() {
        owner.player.snapTo(Vec3.atBottomCenterOf(lip.above()).add(-2.25, 0, 0), -90, 26);
        command("command mine " + name + " iron 3");
        test.assertTrue(slot.active().isPresent() && slot.plan().getFirst().action().equals("mine_iron"), owner.message);
        mining = slot.active().orElseThrow();
    }

    private void interject(String message) {
        initial = calls + 1;
        command("talk " + name + " " + message);
        test.assertValueEqual(calls, initial, owner.message);
        test.assertTrue(manager.agents().suspended(ID), "Fixed order kept moving while waiting");
    }

    private void fixedOrders(GameTestSequence seq) {
        var ore = lip.above();
        var level = test.getLevel();
        String reply = "{\"decision\":\"reply\",\"message\":\"No hostiles nearby.\"}";
        seq.thenExecuteAfter(2, () -> {
            bot.snapTo(Vec3.atBottomCenterOf(ore.west().south(2)), 0, 0);
            bot.setOnGround(true);
            bot.setDeltaMovement(Vec3.ZERO);
            bot.getInventory().setItem(1, new ItemStack(Items.IRON_PICKAXE));
            for (int i = 0; i < 3; i++) {
                var pos = ore.south(i);
                var before = level.getBlockState(pos);
                owner.fixture.defer(() -> level.setBlockAndUpdate(pos, before));
                level.setBlockAndUpdate(pos, Blocks.IRON_ORE.defaultBlockState());
            }
            mine();
            command("talk " + name + " 打住");
            test.assertTrue(slot.active().isEmpty() && !slot.isCurrent(mining), "Delayed mining ticket survived");
            idle();
            mine();
            interject("不要挖铁矿，告诉我附近的情况");
            test.assertTrue(pending.complete(decode(reply)), "Negated reply missing");
        }).thenExecuteAfter(6, () -> {
            idle();
            for (int i = 0; i < 3; i++)
                test.assertTrue(level.getBlockState(ore.south(i)).is(Blocks.IRON_ORE), "Mined after negation");
            mine();
            interject("告诉我附近的情况");
            test.assertTrue(role.action().equals("mine_iron") && role.phase().equals("running"), "Lost active mine");
            test.assertTrue(pending.complete(decode(reply)), "Harmless reply missing");
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(manager.agents().status(ID).isEmpty() && slot.isCurrent(mining),
                    "Harmless chat displaced the original order: " + slot.status());
            interject("Still safe?");
            level.removeBlock(ore, false);
            level.setBlockAndUpdate(ore, Blocks.IRON_ORE.defaultBlockState());
            test.assertTrue(pending.complete(decode(reply)), "Changed site reply missing");
        }).thenExecuteAfter(2, () -> {
            idle();
            test.assertTrue(slot.outcome().state() == State.CANCELLED, "Restored a replaced target");
            mine();
            interject("Can we continue?");
            GameTestApi.resetDamageTimers(owner.player);
            owner.literals.clear();
            test.assertTrue(owner.player.hurtServer(level, owner.player.damageSources().generic(), 1),
                    "Owner damage fixture failed");
            test.assertTrue(!slot.isCurrent(mining) && manager.agents().status(ID).isEmpty()
                    && owner.literals.size() == 1 && owner.literals.getFirst().contains("stopped"),
                    "Injury left a pending decision or lost the private receipt " + owner.literals);
            pending.complete(decode(HOLD));
        }).thenExecuteAfter(3, () -> {
            idle();
            test.assertTrue(level.getBlockState(ore).is(Blocks.IRON_ORE), "Late decision restarted mining");
            mine();
            interject("Anyone nearby?");
            test.assertTrue(pending.completeExceptionally(new IllegalStateException()), "No pending decision");
        }).thenExecuteAfter(2, () -> {
            idle();
            mine();
            interject("Is that safe?");
            test.assertTrue(pending.complete(decode(HOLD)), "No pending decision");
            command("command follow " + name);
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(slot.active().isPresent() && slot.plan().getFirst().action().equals("follow"),
                    "Late response displaced a newer order: " + slot.status());
            interject("你在做什么？");
            test.assertTrue(role.action().equals("follow") && role.phase().equals("running"), "Lost fixed follow");
            command("talk " + name + " 暂停");
            test.assertTrue(pending.isCancelled(), "Late answer survived stop");
            idle();
            bot.getInventory().clearContent();
            bot.getInventory().setItem(0, new ItemStack(Items.COBBLESTONE, 5));
            mine();
        }).thenWaitUntil(() -> test.assertTrue(slot.pause().isPresent(), "Expected missing pickaxe"))
                .thenExecute(() -> {
            interject("Are there mobs?");
            bot.getInventory().setItem(1, new ItemStack(Items.IRON_PICKAXE));
            command("command resume " + name);
            test.assertTrue(slot.pause().isPresent(), "Resume bypassed a pending conversation");
            test.assertTrue(pending.complete(decode(reply)), "Missing reply during supply pause");
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(slot.pause().isPresent() && slot.active().filter(mining::equals).isPresent(),
                    "Chat restarted a supply pause");
            command("talk " + name + " 不要再挖");
            test.assertTrue(slot.active().isEmpty() && slot.pause().isEmpty(), "Negation kept a paused order");
        }).thenExecuteAfter(2, () -> {
            idle();
            command("command stop " + name);
            for (int i = 0; i < 3; i++) level.removeBlock(ore.south(i), false);
            bot.snapTo(Vec3.atBottomCenterOf(lip.above()), 0, 0);
            bot.setOnGround(true);
            bot.setDeltaMovement(Vec3.ZERO);
            point(lip);
            bot.getInventory().setItem(0, new ItemStack(Items.COBBLESTONE, 2));
            fixedOnce("command bridge " + name + " 3");
            test.assertTrue(slot.pause().isPresent(), "Expected a supply pause: " + owner.message);
            var request = slot.active().orElseThrow().requestId();
            bot.getInventory().setItem(0, new ItemStack(Items.COBBLESTONE, 5));
            var before = manager.stats().snapshot();
            fixedOnce("command resume " + name);
            test.assertTrue(slot.pause().isEmpty() && slot.outcome().state() == State.AWAIT_CONFIRM
                    && owner.message.contains("/minebot command confirm " + name), owner.message);
            fixedOnce("command confirm " + name);
            test.assertTrue(slot.outcome().state() == State.RUNNING
                    && slot.active().orElseThrow().requestId().equals(request), slot.status());
            var after = manager.stats().snapshot();
            test.assertValueEqual(after.requests(), before.requests(), "Supply resume requested a decision");
            test.assertValueEqual(after.transports(), before.transports(), "Supply resume contacted the model");
            command("talk " + name + " 停止");
            idle();
            point(lip);
            fixedOnce("command bridge " + name + " 3");
            test.assertTrue(slot.outcome().state() == State.AWAIT_CONFIRM, slot.status());
            command("talk " + name + " 停下");
            idle();
            priorOrders = manager.stats().snapshot().orders().attempts();
        });
    }

    private void complete(GameTestSequence seq) {
        seq.thenExecute(() -> begin(GOAL)).thenExecuteAfter(500, () -> {
            check(0);
            test.assertValueEqual(calls, initial, "Concurrent periodic request while waiting");
            test.assertTrue(pending.complete(decode(HOLD)) && slot.active().isEmpty(), "Executed in callback");
        }).thenExecuteAfter(2, () -> test.assertValueEqual(slot.plan().size(), 2, slot.status()))
                .thenWaitUntil(this::segmentDone)
                .thenExecute(() -> {
                    check(0);
                    test.assertValueEqual(role.remaining(), 3, "Hold consumed construction budget");
                    test.assertTrue(pending.complete(decode(BUILD)), "Missing continuation");
                }).thenExecuteAfter(10, () -> {
                    check(0);
                    test.assertValueEqual(slot.plan().size(), 2, owner.message);
                    test.assertValueEqual(slot.plan().getFirst().action(), "hold", slot.status());
                }).thenWaitUntil(this::segmentDone)
                .thenExecute(() -> {
                    check(3);
                    test.assertTrue(role.placed() == 3 && role.remaining() == 0, "Wrong receipts " + role);
                    test.assertTrue(pending.complete(decode("{\"decision\":\"finish\"}")), "Missing completion");
                }).thenExecuteAfter(20, () -> {
                    check(3);
                    test.assertTrue(manager.agents().status(ID).isEmpty(), "Still active after finish");
                    test.assertTrue(owner.literals.stream().anyMatch(line -> line.contains("Task complete.")), owner.message);
                });
    }

    private void segmentDone() {
        test.assertTrue(slot.outcome().state() == State.DONE && role.phase().equals("done") && !pending.isDone(),
                slot.status() + " · " + owner.message + " · " + role);
    }
}
