package dev.minebot;

import dev.minebot.OverheadTest.Viewer;
import dev.minebot.bot.BotId;
import dev.minebot.fixtures.EnglishCases;
import dev.minebot.task.Outcome.State;
import dev.minebot.task.TaskSlot;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

public final class EnglishTripTest {
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000180"));
    private GameTestHelper test;
    private Viewer owner;
    private EnglishCases model;
    private ServerPlayer bot;
    private TaskSlot slot;
    private BlockPos ore, other;
    private int previousCalls, previousTrips;

    @GameTest(environment = "minebot-gametest:english", maxTicks = 2000)
    public void oneRequestPerTrip(GameTestHelper test) throws ReflectiveOperationException {
        this.test = test;
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        ore = test.absolutePos(new BlockPos(7, 54, 11)).immutable();
        other = ore.north(8).east(3);
        var camp = ore.north(3);
        var min = ore.offset(-6, -1, -10);
        var max = ore.offset(6, 2, 5);
        for (var p : BlockPos.betweenClosed(min, max.below(3)))
            test.getLevel().setBlockAndUpdate(p, Blocks.STONE.defaultBlockState());
        owner = new Viewer(test, camp.west(2), "Foreman");
        var issuer = owner.player.getUUID();
        model = new EnglishCases(issuer);
        owner.fixture.defer(model::close);
        var world = server.getWorldPath(LevelResource.ROOT);
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var dir = Files.createDirectory(world.resolve("english-trip"));
                var name = world.toAbsolutePath().normalize().getFileName();
                var config = Files.writeString(dir.resolve("bots.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000180","name":"MB-Trip",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(name, ID.value(), issuer, camp.getX(), camp.getY(), camp.getZ()));
                Files.writeString(dir.resolve("policy.json"), """
                        {"enableAI":false,"allowedWorlds":["%s"],
                         "allowedRegions":[{"world":"%s","dimension":"minecraft:overworld",
                         "min":[%d,%d,%d],"max":[%d,%d,%d]}],"deniedRegions":[]}
                        """.formatted(name, name, min.getX(), min.getY(), min.getZ(),
                                max.getX(), max.getY(), max.getZ()));
                return SessionFixture.prepareSession(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        owner.fixture.whenActive(test, loaded, manager -> {
            var seq = owner.fixture.loadCourse(test, min, max);
            seq.thenExecuteAfter(1, () -> owner.fixture.joinActive(ID))
                    .thenWaitUntil(() -> test.assertTrue(manager.body(ID).isPresent(), "Joining"))
                    .thenExecuteAfter(3, () -> {
                        slot = manager.task(ID).orElseThrow();
                        bot = manager.body(ID).orElseThrow();
                        send("command mine MB-Trip iron 99");
                        send("talk MB-Trip");
                        test.assertValueEqual(model.calls(), 0, "Invalid order reached the model");
                    });
            trip(seq, false);
            trip(seq, true);
            interrupted(seq, true);
            interrupted(seq, false);
            seq.thenExecute(() -> {
                var s = manager.stats().snapshot();
                test.assertTrue(s.commands() >= 11, "Accepted commands including status queries");
                test.assertValueEqual(model.trips(), 4, "Initial requests");
                test.assertValueEqual(model.completions(), 2, "Two completed trips");
                test.assertTrue(model.calls() >= 7, "Missing periodic and end-of-plan updates");
                test.assertValueEqual(s.orders().attempts(), 2L, "Only installed plans are Runner orders");
                test.assertValueEqual(s.orders().successes(), 2L, "Both mining trips completed");
                test.assertValueEqual(s.requests().attempts(), (long) model.calls(), "Each decision counted once");
                test.assertValueEqual(s.requests().pending(), 0L, "Open requests");
                test.assertValueEqual(s.requests().cancellations(), 1L, "Stopped before reply");
                test.assertValueEqual(s.requests().failures(), 1L, "Original vein lost");
                test.assertValueEqual(s.transports().attempts(), 0L, "In-process model used HTTP");
                test.assertValueEqual(s.modelNanos().total(), 3L, "Missing replies");
                test.assertValueEqual(s.firstActionNanos().total(), 2L, "Expected two first inputs");
                test.assertValueEqual(s.endNanos().total(), 2L, "Missing terminal samples");
                test.assertTrue(s.tickNanos().total() >= 400 && s.tickNanos().percentile(.95) > 0,
                        "No real server tick timings");
                test.assertTrue(s.runnerNanos().total() > 0 && s.runnerNanos().percentile(.95) > 0
                                && s.tickNanos().total() - s.runnerNanos().total() >= 390,
                        "Missing actor samples or work continued during a delayed decision");
                test.assertTrue(s.pathBacklog().total() >= 400, "Missing search backlog samples");
            });
            seq.thenSucceed();
        });
    }

    private void send(String tail) {
        test.getLevel().getServer().getCommands().performPrefixedCommand(
                owner.player.createCommandSourceStack(), "/minebot " + tail);
    }

    private List<BlockPos> vein(BlockPos center) {
        return List.of(center.west(), center, center.east());
    }

    private void begin() {
        previousCalls = model.calls();
        previousTrips = model.trips();
        bot.snapTo(Vec3.atBottomCenterOf(ore.north(3)), 0, 0);
        bot.setOnGround(true);
        bot.getInventory().clearContent();
        bot.getInventory().setSelectedItem(new ItemStack(Items.IRON_PICKAXE));
        owner.player.getInventory().clearContent();
        owner.player.snapTo(Vec3.atBottomCenterOf(ore.north(3).west(2)), 0, 0);
        for (var center : List.of(ore, other))
            for (var p : vein(center)) bot.level().setBlockAndUpdate(p, Blocks.IRON_ORE.defaultBlockState());
        owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
        send("talk MB-Trip " + EnglishCases.ORDER);
        test.assertTrue(slot.active().isEmpty() && owner.message.contains("Received"), owner.message);
        test.assertValueEqual(model.calls() - previousCalls, 1, "Initial model calls");
    }

    private void checkOtherVein() {
        long wrongTargets = vein(other).stream().filter(p -> !bot.level().getBlockState(p).is(Blocks.IRON_ORE)).count();
        test.assertValueEqual(wrongTargets, 0L, "Mined a new target");
        test.assertValueEqual(model.trips() - previousTrips, 1, "Restarted the trip");
    }

    private void trip(GameTestSequence seq, boolean busy) {
        seq.thenExecute(this::begin);
        var distractors = new java.util.ArrayList<net.minecraft.world.entity.Entity>();
        if (busy) {
            for (int i = 1; i <= 5; i++) {
                int step = i;
                seq.thenExecuteAfter(40, () -> {
                    var mob = test.spawnWithNoFreeWill(GameTestApi.zombie(), ore.east(6).south(step).subtract(test.absolutePos(BlockPos.ZERO)));
                    owner.fixture.defer(mob::discard);
                    distractors.add(mob);
                    owner.player.snapTo(Vec3.atBottomCenterOf(ore.north(3 + step).west(2)), 0, 0);
                    int before = owner.messages;
                    send("bot status MB-Trip");
                    test.assertTrue(owner.messages > before && owner.message.contains("pending"), owner.message);
                });
            }
        }
        seq.thenExecuteAfter(busy ? 200 : 4, () -> {
            // This trial covers safe completion after transients during a slow reply.
            distractors.forEach(net.minecraft.world.entity.Entity::discard);
            owner.player.snapTo(Vec3.atBottomCenterOf(ore.north(8)), 0, 0);
            owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(other));
            test.assertValueEqual(bot.getMainHandItem().getDamageValue(), 0, "Mined before reply");
            test.assertValueEqual(model.calls() - previousCalls, 1, "Overlapping transport");
            test.assertTrue(model.reply() && slot.active().isEmpty(), "Executed in callback");
        }).thenExecuteAfter(1, () -> {
            test.assertValueEqual(slot.plan().size(), 3, owner.message);
            test.assertTrue(slot.pending().isEmpty(), "Reply still pending");
        }).thenWaitUntil(() -> test.assertTrue(slot.plan().size() < 3, slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(bot.getInventory().countItem(Items.RAW_IRON), 3, "Natural pickups");
                    test.assertValueEqual(bot.getMainHandItem().getDamageValue(), 3, "Survival wear");
                    for (var p : vein(ore)) test.assertTrue(bot.level().getBlockState(p).isAir(), "Original vein");
                    if (busy) owner.player.snapTo(Vec3.atBottomCenterOf(ore.north(8).west(4)), 0, 0);
                }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(slot.outcome().state(), State.DONE, owner.message);
                    test.assertTrue(bot.distanceToSqr(owner.player) <= 12.25, "Returned to an outdated position");
                    test.assertValueEqual(slot.outcome().completed(), 3, "Verified toss");
                    test.assertValueEqual(bot.getInventory().countItem(Items.RAW_IRON), 0, "Bot kept drops");
                }).thenWaitUntil(() -> {
                    // This embedded player has no network tick. Run vanilla collection, including pickup delay.
                    owner.player.doTick();
                    test.assertValueEqual(owner.player.getInventory().countItem(Items.RAW_IRON), 3, "Owner pickup");
                }).thenExecuteAfter(12, this::checkOtherVein);
    }

    private void interrupted(GameTestSequence seq, boolean stop) {
        seq.thenExecute(this::begin).thenExecuteAfter(8, () -> {
            owner.player.snapTo(Vec3.atBottomCenterOf(ore.north(8)), 0, 0);
            owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(other));
            if (stop) send("command stop MB-Trip");
            else bot.level().removeBlock(ore, false);
            test.assertValueEqual(model.reply(), !stop, "Request cancellation");
        }).thenExecuteAfter(30, () -> {
            test.assertTrue(slot.active().isEmpty() && slot.pending().isEmpty(), slot.status());
            if (!stop) {
                int before = owner.messages;
                test.assertTrue(owner.literals.stream().anyMatch(s -> s.contains("target")), owner.message);
                send("bot status MB-Trip");
                test.assertTrue(owner.messages > before && !owner.message.contains("pending"), owner.message);
            }
            for (var p : vein(ore))
                test.assertValueEqual(bot.level().getBlockState(p).is(Blocks.IRON_ORE), stop || !p.equals(ore), "Ore");
            test.assertValueEqual(bot.getMainHandItem().getDamageValue(), 0, "Late mining");
            test.assertValueEqual(bot.getInventory().countItem(Items.RAW_IRON), 0, "Unexpected pickup");
            test.assertValueEqual(owner.player.getInventory().countItem(Items.RAW_IRON), 0, "Unexpected delivery");
            checkOtherVein();
        });
    }

    @GameTest
    public void rejectOffThreadTick(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var rejected = CompletableFuture.supplyAsync(() -> {
            try {
                MineBot.onServerTick(server);
                return false;
            } catch (IllegalStateException expected) {
                return true;
            }
        });
        test.startSequence().thenWaitUntil(() -> test.assertTrue(rejected.isDone(), "Awaiting worker"))
                .thenExecute(() -> test.assertTrue(rejected.resultNow(), "Worker accepted as game thread"))
                .thenSucceed();
    }
}
