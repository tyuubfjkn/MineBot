package dev.minebot;

import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.MineBotCommand;
import dev.minebot.nav.FollowTask;
import dev.minebot.nav.TimedFollow;
import dev.minebot.task.Outcome.State;
import dev.minebot.task.Step;
import dev.minebot.task.Ticket;
import dev.minebot.task.WorldActions;
import dev.minebot.world.WorldWatch;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

public final class FollowTest {
    // The suspended bridge can extend beyond its structure into a neighboring course.
    private static final BlockPos TRAIL_START = new BlockPos(1, 68, 2);
    private static final BotId PET = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000090"));
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000088"));
    private final Map<BlockPos, BlockState> course = new HashMap<>();
    private BlockPos start;
    private OverheadTest.Viewer owner;
    private SessionManager manager;
    private String name;

    private static final BotId PACE = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000091"));
    private static final BlockPos RUNWAY = new BlockPos(1, 89, 2);

    @GameTest(environment = "minebot-gametest:wolf_pace", maxTicks = 2000)
    public void keepPaceWithTamedWolf(GameTestHelper test) throws ReflectiveOperationException {
        name = "MB-Pace";
        start = test.absolutePos(RUNWAY);
        for (var p : BlockPos.betweenClosed(start.offset(-1, -1, -2), start.offset(76, -1, 2)))
            test.getLevel().setBlockAndUpdate(p, Blocks.STONE.defaultBlockState());
        join(test, PACE, "00000000-0000-8000-8000-000000000091", start.east(11),
                () -> new Trials(test).begin());
    }

    private final class Trials {
        final GameTestHelper test;
        final ServerPlayer bot = manager.requireBody(PACE);
        final Vec3 origin = Vec3.atBottomCenterOf(start);
        final double normal = bot.getAttributeValue(Attributes.MOVEMENT_SPEED);
        final List<Integer> wolves = new ArrayList<>();
        final List<Integer> bots = new ArrayList<>();

        Trials(GameTestHelper test) { this.test = test; }

        void begin() {
            if (wolves.size() < 10) {
                bot.snapTo(origin.add(20, 0, 0), 0, 0);
                var wolf = test.spawn(WorldTestTypes.wolf(), RUNWAY);
                wolf.tame(owner.player);
                wolf.setOrderedToSit(false);
                wolf.snapTo(origin, -90, 0);
                wolf.setOnGround(true);
                sample(wolf, origin, 0, -1);
            } else if (bots.size() < 10) {
                reset();
                sample(bot, origin, 0, -1);
            } else {
                double ratio = median(bots) / median(wolves);
                System.out.println("MineBot pace 10->4 ticks wolves=" + wolves + " bots=" + bots
                        + " median ratio=" + ratio + " teleports=0");
                test.assertTrue(ratio >= 0.90 && ratio <= 1.10, "Outside wolf pace window: " + ratio);
                moveOwner(7);
                reset();
                sprint(0, origin, 7);
            }
        }

        void reset() {
            bot.snapTo(origin, -90, 0);
            bot.setDeltaMovement(Vec3.ZERO);
            bot.setOnGround(true);
            command(test, "follow");
        }

        double median(List<Integer> times) {
            var sorted = times.stream().sorted().toList();
            return (sorted.get(4) + sorted.get(5)) / 2.0;
        }

        void sample(Entity runner, Vec3 previous, int tick, int entered) {
            double gap = runner.position().distanceTo(owner.player.position());
            test.assertTrue(tick < 90 && runner.isAlive() && runner.position().distanceTo(previous) < 0.9,
                    "Stalled or teleported " + runner + " gap=" + gap + " tick=" + tick);
            if (tick == 0) test.assertTrue(Math.abs(gap - 11) < 0.001, "Bad starting gap " + gap);
            int crossing = entered < 0 && gap <= 10 ? tick : entered;
            if (gap <= 4) {
                test.assertTrue(crossing >= 0 && tick > crossing, "Skipped 10->4 interval");
                if (runner == bot) {
                    bots.add(tick - crossing);
                    command(test, "stop");
                    unboosted();
                } else {
                    wolves.add(tick - crossing);
                    runner.discard();
                }
                test.runAfterDelay(1, this::begin);
                return;
            }
            var current = runner.position();
            test.runAfterDelay(1, () -> sample(runner, current, tick + 1, crossing));
        }

        void unboosted() {
            test.assertTrue(!bot.isSprinting() && bot.getAttributeValue(Attributes.MOVEMENT_SPEED) == normal,
                    "Follow speed leaked");
        }

        void sprint(int tick, Vec3 previous, double worst) {
            // Script only the owner at vanilla sprint pace. The companion uses real Carpet input.
            owner.player.snapTo(origin.add(7 + Math.min(64, tick * 0.2806), 0, 0), -90, 0);
            owner.player.setOnGround(true);
            var current = bot.position();
            double gap = current.distanceTo(owner.player.position());
            double peak = Math.max(worst, gap);
            test.assertTrue(current.distanceTo(previous) < 0.9 && gap < 12 && current.y == origin.y,
                    "Lost sprinting owner or teleported at tick " + tick + ", gap " + gap);
            if (tick < 265) {
                test.runAfterDelay(1, () -> sprint(tick + 1, current, peak));
                return;
            }
            System.out.println("MineBot 64-block sprint max gap=" + peak + " settled=" + gap + " teleports=0");
            test.assertTrue(gap >= 2 && gap <= 3 && bot.zza == 0, "Did not settle beside owner");
            unboosted();
            command(test, "stop");
            moveOwner(11);
            bot.snapTo(origin, -90, 0);
            bot.setDeltaMovement(Vec3.ZERO);
            bot.setOnGround(true);
            test.runAfterDelay(3, this::checkInputs);
        }

        void checkInputs() {
            var slot = manager.requireTask(PACE);
            var ticket = slot.begin(UUID.randomUUID());
            test.assertTrue(slot.accept(ticket, List.of(new Step("follow", "owner", 0))), "AI follow rejected");
            var movement = new FollowTask(manager);
            movement.tick(ticket, owner.player, false);
            moveOwner(12);
            movement.tick(ticket, owner.player, false);
            test.assertTrue(bot.isSprinting(), "AI follow did not sprint");
            command(test, "return");
            unboosted();
            manager.runner().tick(PACE);
            unboosted();
            recede();
            test.assertTrue(bot.isSprinting(), "Direct follow did not sprint");
            // Remove one shoulder between arming and consuming input. The centre is still walkable.
            test.getLevel().setBlockAndUpdate(start.east().north().below(), Blocks.AIR.defaultBlockState());
            manager.guard().beforeInput(PACE, bot);
            unboosted();
            command(test, "stop");
            recede();
            unboosted();
            command(test, "stop");
            test.getLevel().setBlockAndUpdate(start.east().north().below(), Blocks.STONE.defaultBlockState());
            recede();
            test.assertTrue(bot.isSprinting(), "Follow stayed slow after road repair");
            command(test, "stop");
            unboosted();
            recede();
            test.assertTrue(bot.isSprinting(), "Expected sprint before owner changed mode");
            owner.player.setGameMode(GameType.CREATIVE);
            unboosted();
            test.assertTrue(slot.active().isEmpty() && bot.zza == 0, "Mode change left a live follow");
            owner.player.setGameMode(GameType.SURVIVAL);
            moveOwner(13);
            var before = bot.position();
            test.runAfterDelay(4, () -> {
                test.assertTrue(slot.active().isEmpty() && bot.position().distanceTo(before) < 0.01,
                        "Restoring survival restarted follow or teleported");
                unboosted();
                fixedReturn("retreat", GameType.CREATIVE, () ->
                        fixedReturn("return", GameType.SPECTATOR, this::delayedRetreat));
            });
        }

        void delayedRetreat() {
            bot.snapTo(origin, -90, 0);
            bot.setOnGround(true);
            bot.setDeltaMovement(Vec3.ZERO);
            moveOwner(7);
            var actions = new WorldActions(manager);
            var run = UUID.randomUUID();
            var player = owner.player.getUUID();
            actions.capture(run, player, PACE);
            moveOwner(14);
            test.assertTrue(actions.install(run, player, Map.of(PACE,
                    List.of(new Step("hold", "self", 1), new Step("retreat", "owner", 0)))),
                    "Could not schedule a one-shot retreat");
            owner.player.setGameMode(GameType.SURVIVAL);
            moveOwner(24);
            test.runAfterDelay(105, () -> {
                var slot = manager.requireTask(PACE);
                test.assertTrue(slot.active().isEmpty() && slot.outcome().state() == State.DONE
                                && bot.position().distanceTo(origin.add(7, 0, 0)) <= 4.5,
                        "Late retreat tracked a moving owner: " + slot.status() + " " + bot.position());
                actions.release(run, PACE);
                test.runAfterDelay(4, () -> obstacle(true));
            });
        }

        void fixedReturn(String verb, GameType mode, Runnable done) {
            bot.snapTo(origin, -90, 0);
            bot.setOnGround(true);
            bot.setDeltaMovement(Vec3.ZERO);
            moveOwner(7);
            owner.player.setGameMode(mode);
            command(test, verb);
            moveOwner(24);
            test.runAfterDelay(80, () -> {
                var slot = manager.requireTask(PACE);
                test.assertTrue(slot.active().isEmpty() && slot.outcome().state() == State.DONE,
                        verb + " did not finish: " + slot.status());
                test.assertTrue(bot.position().distanceTo(origin.add(7, 0, 0)) <= 4.5,
                        verb + " followed the moving owner in " + mode + " at " + bot.position());
                unboosted();
                done.run();
            });
        }

        void obstacle(boolean ice) {
            // Both courses start with a sprint lane. Ice flanks the stone path before
            // covering it entirely. The other course has two exposed right-angle turns.
            for (int x = 8; x <= 25; x++) {
                for (int z = -2; z <= 2; z++) {
                    boolean path = x < 12 ? z == 0 : x == 12 ? z >= 0 : z == 2;
                    var floor = ice
                            ? (x <= 15 && (z != 0 || x >= 14) ? Blocks.PACKED_ICE : Blocks.STONE)
                            : (path ? Blocks.STONE : Blocks.AIR);
                    test.getLevel().setBlockAndUpdate(start.offset(x, -1, z), floor.defaultBlockState());
                }
            }
            moveOwner(9);
            reset();
            // A zero vertical step after snapTo skips the floor collision on the first
            // travel tick. Start with the downward velocity of a grounded player.
            bot.setDeltaMovement(0, -0.0784, 0);
            chaseObstacle(ice, 0, origin, false, false);
        }

        void chaseObstacle(boolean ice, int tick, Vec3 previous, boolean sprinted, boolean challenged) {
            double travel = 9 + tick * 0.22;
            double south = ice ? 0 : Math.clamp(travel - 12, 0, 2);
            double east = Math.min(travel - south, ice ? 22 : 24);
            owner.player.snapTo(origin.add(east, 0, south), south > 0 && south < 2 ? 0 : -90, 0);
            owner.player.setOnGround(true);
            var current = bot.position();
            double gap = current.distanceTo(owner.player.position());
            int x = bot.blockPosition().getX() - start.getX();
            String detail = (ice ? "Ice" : "Bend") + " tick=" + tick + " at=" + current + " gap=" + gap;
            test.assertTrue(tick < 160 && gap < 12 && current.distanceTo(previous) < 0.9,
                    "Stalled, lost owner or teleported: " + detail);
            test.assertTrue(current.y == origin.y && bot.onGround(), "Left ground: " + detail);
            test.assertTrue(bot.getHealth() == 20, "Health " + bot.getHealth() + ": " + detail);
            var floor = test.getLevel().getBlockState(bot.blockPosition().below());
            test.assertTrue(floor.is(Blocks.STONE), "Unsafe floor " + floor + ": " + detail);
            if (x >= 8) unboosted();
            // Require a moving, distant owner in the danger zone, even if sprint was
            // interrupted earlier. A stationary owner would suppress sprint by itself.
            boolean moving = ice ? east < 22 : east < 24;
            boolean exposed = ice ? x >= 9 && x <= 12 : x == 12 && current.z > origin.z + 0.5;
            boolean tested = challenged || exposed && moving && gap >= 6;
            var slot = manager.requireTask(PACE);
            if (ice ? slot.outcome().state() == State.BLOCKED : !moving && gap <= 3 && bot.zza == 0) {
                test.assertTrue(sprinted && tested && (ice ? x == 13 && bot.zza == 0 : x >= 21),
                        "Missed sprint approach, moving hazard or safe finish: " + detail);
                command(test, "stop");
                unboosted();
                if (ice) test.runAfterDelay(2, () -> obstacle(false));
                else test.succeed();
                return;
            }
            boolean accelerated = sprinted || x < 6 && bot.isSprinting();
            test.runAfterDelay(1, () -> chaseObstacle(ice, tick + 1, current, accelerated, tested));
        }

        void recede() {
            moveOwner(10);
            command(test, "follow");
            manager.runner().tick(PACE);
            moveOwner(11);
            manager.runner().tick(PACE);
        }
    }

    @GameTest(environment = "minebot-gametest:companion_follow", maxTicks = 500)
    public void catchUpOnFootAndAfterRespawn(GameTestHelper test) throws ReflectiveOperationException {
        name = "MB-Trail";
        start = test.absolutePos(TRAIL_START);
        for (int x = 0; x <= 14; x++)
            test.getLevel().setBlockAndUpdate(start.east(x).below(), Blocks.STONE.defaultBlockState());
        join(test, PET, "00000000-0000-8000-8000-000000000090", start.east(12), () -> {
            var bot = manager.body(PET).orElseThrow();
            var slot = manager.task(PET).orElseThrow();
            var origin = Vec3.atBottomCenterOf(start);
            bot.snapTo(origin, 0, 0);
            bot.setOnGround(true);
            for (String order : List.of("retreat", "return")) {
                command(test, order);
                manager.runner().tick(PET);
                test.assertValueEqual(bot.position(), origin, "Teleported on " + order);
            }
            var indirect = slot.begin(UUID.randomUUID());
            test.assertTrue(slot.accept(indirect, List.of(new Step("follow", "owner", 0))), "Indirect follow");
            var walk = new FollowTask(manager);
            walk.tick(indirect, owner.player, false);
            test.assertValueEqual(bot.position(), origin, "Indirect follow teleported");
            command(test, "follow");
            var ticket = slot.active().orElseThrow();
            walk.walkTo(ticket, owner.player, start.east(12));
            test.assertValueEqual(bot.position(), origin, "Fixed stance teleported");
            owner.player.snapTo(origin.add(11.9, 0, 0), 0, 0);
            manager.runner().tick(PET);
            test.assertValueEqual(bot.position(), origin, "Teleported at 11.9 blocks");
            moveOwner(12);
            bot.setDeltaMovement(0.15, -0.4, 0);
            bot.fallDistance = 5;
            manager.runner().tick(PET);
            test.assertTrue(bot.distanceToSqr(owner.player) <= 16 && slot.isCurrent(ticket),
                    "No immediate catch-up at 144 squared distance");
            test.assertTrue(bot.getDeltaMovement().equals(Vec3.ZERO) && bot.fallDistance == 0 && bot.zza == 0,
                    "Old movement survived catch-up");
            bot.snapTo(origin, 0, 0);
            command(test, "wait");
            test.assertValueEqual(walk.tick(ticket, owner.player, false).state(), State.CANCELLED, "Wait failed");
            command(test, "follow");
            ticket = slot.active().orElseThrow();
            command(test, "stop");
            test.assertValueEqual(walk.tick(ticket, owner.player, false).state(), State.CANCELLED, "Stop failed");
            command(test, "follow");
            ticket = slot.active().orElseThrow();
            slot.interrupt("unsafe movement");
            test.assertValueEqual(walk.tick(ticket, owner.player, false).state(), State.CANCELLED, "Interrupted follow");
            test.assertValueEqual(bot.position(), origin, "Stale movement displaced a held companion");
            blockedLanding(test, bot, origin);
        });
    }

    private void blockedLanding(GameTestHelper test, ServerPlayer bot, Vec3 origin) {
        var level = test.getLevel();
        var island = start.east(24);
        var landing = island.east(2);
        level.setBlockAndUpdate(island.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(landing.below(), Blocks.STONE.defaultBlockState());
        moveOwner(24);
        command(test, "follow");
        var ticket = manager.task(PET).orElseThrow().active().orElseThrow();
        var cow = test.spawnWithNoFreeWill(GameTestApi.cow(), TRAIL_START);
        cow.snapTo(Vec3.atBottomCenterOf(landing), 0, 0);
        test.assertTrue(WorldWatch.localCamp(owner.player).isEmpty(), "Occupied camp");
        owner.literals.clear();
        for (int i = 0; i < 3; i++) manager.runner().tick(PET);
        test.assertValueEqual(bot.position(), origin, "Occupied landing");
        test.assertValueEqual(owner.literals.size(), 1, "Missing or repeated obstruction");
        cow.snapTo(origin, 0, 0);
        test.assertTrue(bot.startRiding(cow), "Rider setup");
        // Alternate the owner column so every case runs a fresh search within this tick.
        level.setBlockAndUpdate(island.below(), Blocks.AIR.defaultBlockState());
        moveOwner(25);
        manager.runner().tick(PET);
        test.assertTrue(bot.isPassenger() && bot.distanceToSqr(owner.player) >= 144, "Teleported a rider");
        bot.stopRiding();
        cow.discard();
        bot.snapTo(origin, 0, 0);
        level.setBlockAndUpdate(landing, Blocks.LAVA.defaultBlockState());
        moveOwner(23);
        manager.runner().tick(PET);
        test.assertValueEqual(bot.position(), origin, "Lava landing");
        level.setBlockAndUpdate(landing, Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(landing.above(), Blocks.STONE.defaultBlockState());
        moveOwner(24);
        manager.runner().tick(PET);
        test.assertValueEqual(bot.position(), origin, "Blocked headroom");
        level.setBlockAndUpdate(landing.above(), Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(landing.below(), Blocks.SAND.defaultBlockState());
        moveOwner(23);
        test.assertTrue(WorldWatch.localCamp(owner.player).isEmpty(), "First join on loose sand");
        manager.runner().tick(PET);
        test.assertValueEqual(bot.position(), origin, "Unsupported sand landing");
        level.setBlockAndUpdate(landing.below(), Blocks.GRAVEL.defaultBlockState());
        test.assertTrue(WorldWatch.localCamp(owner.player).isEmpty(), "First join on loose gravel");
        level.setBlockAndUpdate(landing.below(2), Blocks.STONE.defaultBlockState());
        test.assertValueEqual(WorldWatch.localCamp(owner.player).orElseThrow(), landing, "Supported gravel");
        level.setBlockAndUpdate(landing.above(2), Blocks.SAND.defaultBlockState());
        moveOwner(24);
        test.assertTrue(WorldWatch.localCamp(owner.player).isEmpty(), "First join below unstable ceiling");
        manager.runner().tick(PET);
        test.assertValueEqual(bot.position(), origin, "Unstable ceiling");
        level.setBlockAndUpdate(landing.above(2), Blocks.AIR.defaultBlockState());
        var falling = FallingBlockEntity.fall(level, landing.above(3), Blocks.SAND.defaultBlockState());
        test.assertTrue(WorldWatch.localCamp(owner.player).isEmpty(), "First join below falling sand");
        falling.discard();
        level.setBlockAndUpdate(landing, Blocks.GRASS_BLOCK.defaultBlockState());
        test.assertValueEqual(WorldWatch.localCamp(owner.player).orElseThrow(), landing.above(), "Grassy step");
        level.setBlockAndUpdate(landing, Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(island.below(), Blocks.STONE.defaultBlockState());
        var remote = start.east(1000000);
        test.assertFalse(level.isLoaded(remote), "Unexpectedly loaded fixture");
        moveOwner(1000000);
        test.assertTrue(WorldWatch.localCamp(owner.player).isEmpty(), "Unloaded camp accepted");
        manager.runner().tick(PET);
        test.assertTrue(!level.isLoaded(remote) && bot.position().equals(origin), "Forced unloaded terrain");
        moveOwner(24);
        level.setBlockAndUpdate(landing, Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(landing.above(), Blocks.STONE.defaultBlockState());
        manager.runner().tick(PET);
        test.assertValueEqual(bot.position(), origin, "Blocked landing after return");
        level.setBlockAndUpdate(landing, Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(landing.above(), Blocks.AIR.defaultBlockState());
        owner.fixture.defer(() -> {
            var current = owner.player.connection.player;
            if (current != owner.player && level.getServer().getPlayerList().getPlayer(current.getUUID()) == current)
                current.connection.onDisconnect(new DisconnectionDetails(Component.literal("Test logout")));
        });
        test.startSequence().thenExecuteAfter(7, () -> {
                    test.assertTrue(bot.blockPosition().equals(landing)
                            && manager.task(PET).orElseThrow().isCurrent(ticket),
                            "Cleared landing did not resume the original follow");
                    manager.onTransition(owner.player, "changed dimension");
                    test.assertTrue(manager.task(PET).orElseThrow().followPending(), "Dimension change forgot follow");
                })
                .thenExecuteAfter(2, () -> respawnAt(test, bot, 11.9))
                .thenWaitUntil(() -> test.assertTrue(bot.getX() > origin.x + 0.05, "Respawn did not resume walking"))
                .thenExecute(() -> {
                    test.assertTrue(manager.task(PET).orElseThrow().continuousFollow()
                            && bot.position().distanceTo(origin) < 1, "Respawn at 11.9 did not walk");
                    respawnAt(test, bot, 12);
                }).thenExecuteAfter(2, () -> {
                    var current = owner.player.connection.player;
                    test.assertTrue(manager.owner(PET).orElseThrow() == current && manager.body(PET).orElseThrow() == bot
                            && bot.distanceToSqr(current) <= 16 && manager.task(PET).orElseThrow().continuousFollow(),
                            "No prompt catch-up after respawn at exactly 12");
                    manager.agents().talk(current.getUUID(), List.of(PET), "换一个");
                    test.assertTrue(manager.agents().suspended(PET), "Missing clarification hold");
                    manager.onTransition(current, "changed dimension");
                    test.assertFalse(manager.requireTask(PET).followPending(),
                            "A clarification hold turned back into follow during transition");
                }).thenSucceed();
    }

    private void respawnAt(GameTestHelper test, ServerPlayer bot, double gap) {
        var old = owner.player.connection.player;
        old.setRespawnPosition(new ServerPlayer.RespawnConfig(
                LevelData.RespawnData.of(old.level().dimension(), start.east(12), 0, 0), true), false);
        test.assertTrue(old.hurtServer(old.level(), old.damageSources().genericKill(), Float.MAX_VALUE), "Death");
        old.connection.handleClientCommand(new ServerboundClientCommandPacket(
                ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
        old.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        var current = old.connection.player;
        test.assertTrue(old != current && current.isAlive(), "No owner replacement");
        var origin = Vec3.atBottomCenterOf(start);
        current.snapTo(origin.add(gap, 0, 0), 0, 0);
        current.setOnGround(true);
        bot.snapTo(origin, 0, 0);
        bot.setDeltaMovement(Vec3.ZERO);
        bot.setOnGround(true);
    }

    @GameTest(environment = "minebot-gametest:navigation", maxTicks = 9000)
    public void rerouteWithoutDigging(GameTestHelper test) throws ReflectiveOperationException {
        name = "MB-Hiker";
        course.clear();
        var level = test.getLevel();
        test.assertFalse(level.getGameRules().get(GameRules.SPAWN_MOBS),
                "Natural mob spawning must be disabled on the navigation course");
        start = test.absolutePos(new BlockPos(1, 18, 2));
        // A suspended road with a wall, an open door, a drop, a one-wide path and a full step.
        for (int x = 0; x <= 100; x++) {
            for (int z = -3; z <= 3; z++) {
                if (x == 42 && z >= -2 || x >= 52 && x <= 60 && z != 0) continue;
                var feet = start.offset(x, 0, z);
                level.setBlockAndUpdate(feet.below(), Blocks.STONE.defaultBlockState());
                if (x == 14 && z <= 1 || (x == 29 || x == 33) && z >= 0 || x == 31 && z != 0) wall(feet, test);
                if (x == 70) level.setBlockAndUpdate(feet, Blocks.STONE.defaultBlockState());
            }
        }
        var door = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, true)
                .setValue(DoorBlock.FACING, Direction.EAST);
        level.setBlock(start.east(31), door, 2);
        level.setBlock(start.east(31).above(), door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER), 2);
        for (var p : BlockPos.betweenClosed(start.offset(0, -1, -3), start.offset(100, 2, 3)))
            course.put(p.immutable(), level.getBlockState(p));
        join(test, ID, "00000000-0000-8000-8000-000000000088", start.east(24), () -> lateWall(test));
    }

    @GameTest(environment = "minebot-gametest:footing", maxTicks = 500)
    public void centerBeforeNarrowIceBend(GameTestHelper test) throws ReflectiveOperationException {
        var id = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000089"));
        name = "MB-Bend";
        start = test.absolutePos(new BlockPos(1, 32, 2));
        var level = test.getLevel();
        level.setBlockAndUpdate(start.below(), Blocks.STONE.defaultBlockState());
        for (int x = 1; x <= 7; x++)
            level.setBlockAndUpdate(start.east(x).below(), Blocks.PACKED_ICE.defaultBlockState());
        for (int z = 1; z <= 8; z++)
            level.setBlockAndUpdate(start.east(7).south(z).below(), Blocks.STONE.defaultBlockState());
        join(test, id, "00000000-0000-8000-8000-000000000089", start.east(7).south(7), () -> {
            var bot = manager.body(id).orElseThrow();
            // Initial fixture placement only. The entire correction must use actual travel.
            bot.snapTo(Vec3.atBottomCenterOf(start).add(0, 0, 0.30), 0, 0);
            bot.setOnGround(true);
            var slot = manager.task(id).orElseThrow();
            var ticket = slot.begin(UUID.randomUUID());
            test.assertTrue(slot.accept(ticket, List.of(new Step("mine_iron", "pointed", 1))), "Skill rejected");
            center(test, new FollowTask(manager), ticket, 0);
        });
    }

    private void center(GameTestHelper test, FollowTask movement, Ticket ticket, int age) {
        var bot = manager.body(ticket.bot()).orElseThrow();
        var result = movement.walkTo(ticket, owner.player, start);
        test.assertTrue(bot.blockPosition().equals(start), "Moved off starting support while centering");
        if (result.state() != State.DONE) {
            test.assertTrue(age < 20 && result.state() == State.RUNNING, "No same-cell centering");
            test.runAfterDelay(1, () -> center(test, movement, ticket, age + 1));
            return;
        }
        test.assertTrue(age > 0 && bot.position().distanceTo(Vec3.atBottomCenterOf(start)) <= 0.16
                && bot.zza == 0, "Reported a stance without correcting the offset");
        command(test, "follow");
        checkIce(test, ticket.bot(), 0);
    }

    private void checkIce(GameTestHelper test, BotId id, int age) {
        var bot = manager.body(id).orElseThrow();
        test.assertTrue(bot.blockPosition().equals(start) && bot.onGround() && bot.getHealth() == 20 && !bot.isSprinting(),
                "Entered the narrow icy bend");
        if (age < 60) {
            test.runAfterDelay(1, () -> checkIce(test, id, age + 1));
            return;
        }
        var slot = manager.task(id).orElseThrow();
        test.assertValueEqual(slot.outcome().state(), State.BLOCKED, "Did not report blocked path");
        System.out.println("MineBot ice blocked gap=" + bot.position().distanceTo(owner.player.position())
                + " teleports=0");
        var view = manager.watch().capture(owner.player, id);
        test.assertTrue(view.terrain().get(start.east().below()).hazard(), "Ice missing from snapshot");
        startSlowDeadEnd(test, id, 200);
    }

    private void startSlowDeadEnd(GameTestHelper test, BotId id, int interval) {
        var slot = manager.task(id).orElseThrow();
        var ticket = slot.begin(UUID.randomUUID());
        test.assertTrue(slot.accept(ticket, List.of(new Step("follow", "owner", 0))), "Follow rejected");
        owner.message = "";
        slowDeadEnd(test, new TimedFollow(manager), ticket, interval, 0);
    }

    private void slowDeadEnd(GameTestHelper test, TimedFollow walk, Ticket ticket, int interval, int elapsed) {
        var slot = manager.task(ticket.bot()).orElseThrow();
        var bot = manager.body(ticket.bot()).orElseThrow();
        var result = walk.tick(ticket, owner.player, interval);
        test.assertTrue(bot.blockPosition().equals(start) && bot.zza == 0, "Entered ice during slow ticks");
        if (result.state() != State.BLOCKED) {
            test.assertTrue(elapsed < 5000 && slot.isCurrent(ticket),
                    "Missed dead end after " + elapsed + " ms at " + interval + " ms per tick");
            test.runAfterDelay(1, () -> slowDeadEnd(test, walk, ticket, interval, elapsed + interval));
            return;
        }
        test.assertValueEqual(elapsed, 3000, "Uniform slow ticks should all count at " + interval + " ms");
        test.assertTrue(owner.message.contains("safe route"), "Missing dead end feedback");
        if (interval == 200) {
            test.runAfterDelay(1, () -> startSlowDeadEnd(test, ticket.bot(), 500));
            return;
        }
        for (int x = 1; x <= 7; x++)
            test.getLevel().setBlockAndUpdate(start.east(x).below(), Blocks.STONE.defaultBlockState());
        test.startSequence().thenExecuteAfter(5, () -> {
            test.assertTrue(slot.active().isEmpty() && bot.zza == 0, "Restarted when the floor changed");
            command(test, "return");
        }).thenWaitUntil(() -> test.assertValueEqual(slot.outcome().state(), State.DONE,
                "Failed to traverse the same bend on stone")).thenExecute(() -> {
            bot.snapTo(Vec3.atBottomCenterOf(start), -90, 0);
            bot.setDeltaMovement(Vec3.ZERO);
            bot.setOnGround(true);
            command(test, "follow");
            followBend(test, bot, bot.position(), 0, 0);
        });
    }

    private void followBend(GameTestHelper test, ServerPlayer bot, Vec3 previous, double peak, int tick) {
        var current = bot.position();
        double gap = current.distanceTo(owner.player.position());
        double worst = Math.max(peak, gap);
        test.assertTrue(tick < 130 && current.y == start.getY() && current.distanceTo(previous) < 0.9
                && !bot.isSprinting(), "Sprinted, fell, teleported or stalled on the narrow bend");
        if (gap <= 3 && bot.zza == 0) {
            System.out.println("MineBot narrow bend max gap=" + worst + " settled=" + gap + " teleports=0");
            command(test, "stop");
            test.succeed();
            return;
        }
        test.runAfterDelay(1, () -> followBend(test, bot, current, worst, tick + 1));
    }

    private void join(GameTestHelper test, BotId id, String body, BlockPos destination, Runnable ready)
            throws ReflectiveOperationException {
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        owner = new OverheadTest.Viewer(test, destination, "Walker");
        var world = server.getWorldPath(LevelResource.ROOT);
        var ownerId = owner.player.getUUID();
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var config = Files.writeString(world.resolve("navigation-test.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"%s","name":"%s",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(world.toAbsolutePath().normalize().getFileName(), id.value(),
                                ownerId, body, name, start.getX(), start.getY(), start.getZ()));
                return SessionFixture.prepareSession(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        owner.fixture.whenActive(test, loaded, sessions -> {
            manager = sessions;
            var setup = id.equals(PACE)
                    ? owner.fixture.loadCourse(test, start.offset(-1, 0, -2), start.offset(76, 0, 2))
                    : id.equals(PET)
                    ? owner.fixture.loadCourse(test, start.offset(-1, 0, -1), start.offset(29, 0, 1))
                    : test.startSequence();
            setup.thenExecute(() -> owner.fixture.joinActive(id))
                    .thenWaitUntil(() -> test.assertTrue(manager.body(id).isPresent(),
                            "Joining " + name + " " + manager.state(id) + " " + owner.message))
                    .thenExecuteAfter(5, ready);
        });
    }

    private void lateWall(GameTestHelper test) {
        var level = test.getLevel();
        // Place a wall after START_SERVER_TICK but before Carpet consumes its input.
        var after = new AtomicReference<Runnable>();
        var displacement = new AtomicReference<Double>();
        var event = new AtomicReference<Runnable>(() -> {
            var bot = manager.body(ID).orElseThrow();
            var before = bot.position();
            wall(start.east(), test);
            after.set(() -> displacement.set(bot.position().distanceTo(before)));
        });
        owner.fixture.defer(() -> {
            event.set(null);
            after.set(null);
        });
        ServerTickEvents.START_SERVER_TICK.register(current -> {
            var change = event.getAndSet(null);
            if (change != null) change.run();
        });
        ServerTickEvents.END_SERVER_TICK.register(current -> {
            var check = after.getAndSet(null);
            if (check != null) check.run();
        });
        // Exercise the complete walking controller even when the target moves 100 blocks away.
        command(test, "retreat");
        test.runAfterDelay(2, () -> {
            test.assertTrue(Double.valueOf(0).equals(displacement.get()),
                    "Late obstruction, moved " + displacement.get());
            level.setBlockAndUpdate(start.east(), Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(start.east().above(), Blocks.AIR.defaultBlockState());
            command(test, "retreat");
            traverse(test, 0, 0);
        });
    }

    private void wall(BlockPos feet, GameTestHelper test) {
        for (int y = 0; y <= 1; y++) test.getLevel().setBlockAndUpdate(feet.above(y), Blocks.STONE.defaultBlockState());
    }

    private void command(GameTestHelper test, String verb) {
        int result = MineBotCommand.dispatch(owner.player, verb + " " + name);
        test.assertValueEqual(result, 1, verb + " failed: " + owner.message);
    }

    private void traverse(GameTestHelper test, int arrivals, int ticks) {
        var bot = manager.body(ID).orElseThrow();
        var slot = manager.task(ID).orElseThrow();
        test.assertTrue(ticks < 1600 && bot.getY() >= start.getY() && bot.getHealth() == 20,
                "Lost on trip " + arrivals + " at " + bot.position() + " " + slot.status());
        if (arrivals == 0 && ticks == 20) {
            double travelled = bot.getX() - start.getX() - 0.5;
            test.assertTrue(travelled > 3.2, "Fell behind walking pace, moved " + travelled);
            var ticket = slot.active().orElseThrow();
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "bot rename " + name + " Hiker"), 1, owner.message);
            owner.fixture.awaitProfiles();
            name = "Hiker";
            command(test, "status");
            test.assertTrue(slot.isCurrent(ticket), "Rename or status replaced movement");
            moveOwner(100);
        }
        if (arrivals == 0 && ticks == 35) {
            command(test, "wait");
            test.assertTrue(slot.held() && bot.zza == 0, "Wait did not release");
        }
        if (arrivals == 0 && ticks == 40) command(test, "retreat");
        if (arrivals == 0 && ticks == 60) {
            var ticket = slot.active().orElseThrow();
            command(test, "stop");
            test.assertTrue(!slot.isCurrent(ticket) && bot.zza == 0, "Stop did not release");
        }
        if (arrivals == 0 && ticks == 65) command(test, "retreat");
        if (ticks > 65 && bot.distanceToSqr(owner.player) <= 16 && bot.onGround()) {
            if (arrivals == 4 && slot.outcome().state() == State.DONE) {
                int changedBlocks = (int) course.entrySet().stream()
                        .filter(entry -> test.getLevel().getBlockState(entry.getKey()) != entry.getValue()).count();
                test.assertValueEqual(changedBlocks, 0, "Unexpected terrain edits");
                test.assertTrue(slot.plan().isEmpty() && bot.zza == 0, "Return did not stop");
                deadEnd(test);
                return;
            }
            if (arrivals < 4) {
                test.assertTrue(!slot.plan().isEmpty(), "Follow ended at destination");
                moveOwner(arrivals % 2 == 0 ? 0 : 100);
                if (arrivals == 3) command(test, "return");
                test.runAfterDelay(1, () -> traverse(test, arrivals + 1, 0));
                return;
            }
        }
        test.assertTrue(ticks <= 65 || slot.outcome().state() == State.RUNNING,
                "Trip " + arrivals + " stopped at " + bot.position() + " " + slot.status() + " " + owner.message);
        test.runAfterDelay(1, () -> traverse(test, arrivals, ticks + 1));
    }

    private void moveOwner(int x) {
        owner.player.snapTo(Vec3.atBottomCenterOf(start.east(x)), 0, 0);
        owner.player.setOnGround(true);
    }

    private void deadEnd(GameTestHelper test) {
        var bot = manager.body(ID).orElseThrow();
        moveOwner(80);
        for (int z = -3; z <= 3; z++) wall(start.offset(94, 0, z), test);
        long before = System.nanoTime();
        command(test, "retreat");
        var slot = manager.task(ID).orElseThrow();
        int tick = bot.tickCount;
        test.startSequence().thenWaitUntil(() -> test.assertValueEqual(slot.outcome().state(), State.BLOCKED,
                "Dead end not reported")).thenExecute(() -> {
            long blockedMillis = (System.nanoTime() - before) / 1_000_000;
            test.assertTrue(blockedMillis <= 5000 && bot.tickCount - tick <= 100,
                    "Late dead end report, ms " + blockedMillis + ", ticks " + (bot.tickCount - tick));
            test.assertTrue(owner.message.contains("safe route") && bot.zza == 0, "Missing reason or still moving");
            var ticket = slot.begin(UUID.randomUUID());
            test.assertTrue(slot.accept(ticket, List.of(new Step("mine_iron", "pointed", 1))), "Skill rejected");
            stance(test, new FollowTask(manager), ticket, 0);
        });
    }

    private void stance(GameTestHelper test, FollowTask movement, Ticket ticket, int ticks) {
        var slot = manager.task(ID).orElseThrow();
        var bot = manager.body(ID).orElseThrow();
        var feet = start.east(99);
        var result = movement.walkTo(ticket, owner.player, feet);
        if (result.state() == State.DONE) {
            test.assertTrue(slot.isCurrent(ticket) && bot.blockPosition().equals(feet) && bot.zza == 0,
                    "Approach completed the parent task or missed the requested stance");
            command(test, "retreat");
            var replacement = slot.active().orElseThrow();
            test.assertTrue(movement.walkTo(ticket, owner.player, start).state() == State.CANCELLED
                    && !slot.finish(ticket, State.BLOCKED, "stale") && slot.isCurrent(replacement),
                    "An old skill interrupted retreat");
            command(test, "stop");
            resumeAfterServerGap(test);
            return;
        }
        test.assertTrue(ticks < 80 && result.state() == State.RUNNING, "Cannot approach " + result);
        test.runAfterDelay(1, () -> stance(test, movement, ticket, ticks + 1));
    }

    private void resumeAfterServerGap(GameTestHelper test) {
        // Reopen the road and issue a fresh follow. The previous retreat must stay stopped.
        for (int z = -3; z <= 3; z++)
            for (int y = 0; y <= 1; y++)
                test.getLevel().setBlockAndUpdate(start.offset(94, y, z), Blocks.AIR.defaultBlockState());
        var bot = manager.body(ID).orElseThrow();
        var slot = manager.task(ID).orElseThrow();
        var ticket = slot.begin(UUID.randomUUID());
        test.assertTrue(slot.accept(ticket, List.of(new Step("follow", "owner", 0))), "Follow rejected");
        var walk = new TimedFollow(manager);
        var initial = bot.position();
        test.runAfterDelay(1, () -> checkGap(test, walk, ticket, initial, 1));
    }

    private void checkGap(GameTestHelper test, TimedFollow walk, Ticket ticket, Vec3 initial, int tick) {
        var slot = manager.task(ID).orElseThrow();
        var bot = manager.body(ID).orElseThrow();
        int elapsed = tick == 12 ? 3250 : 50;
        if (tick == 12) test.assertTrue(bot.position().distanceTo(initial) > 1,
                "Expected active movement before scheduling gap");
        walk.tick(ticket, owner.player, elapsed);
        test.assertTrue(slot.isCurrent(ticket), "Follow stopped after " + elapsed + " ms: " + slot.status());
        if (tick <= 12 || bot.distanceToSqr(owner.player) > 12.25) {
            test.assertTrue(tick < 160, "Did not reach owner after scheduling gap");
            test.runAfterDelay(1, () -> checkGap(test, walk, ticket, initial, tick + 1));
            return;
        }
        command(test, "stop");
        test.assertValueEqual(walk.tick(ticket, owner.player, 3250).state(), State.CANCELLED,
                "Stopped follow restarted");
        test.assertTrue(slot.held() && bot.zza == 0, "Stopped follow still moving");
        test.succeed();
    }
}
