package dev.minebot;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.carpet.ActionDriver;
import dev.minebot.command.MineBotCommand;
import dev.minebot.survival.Needs;
import dev.minebot.task.Outcome;
import dev.minebot.task.TaskSlot;
import dev.minebot.world.ActionGuard;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.AdventureModePredicate;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class MineIronTest {
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000110"));
    private static PlayerBlockBreakEvents.Before intercept;
    private static int breaks;
    private static int authorized;

    @GameTest(environment = "minebot-gametest:mining", maxTicks = 1200)
    public void neverHitCrossingPlayer(GameTestHelper test) throws ReflectiveOperationException {
        test.assertFalse(test.getLevel().getGameRules().get(GameRules.SPAWN_MOBS),
                "Natural spawning must be disabled when testing a specific mining hazard");
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        // Other batches share this flat world. Keep the ten-block shaft and its sightlines
        // above existing ground mobs, both navigation courses, and the Y=110 load arena.
        int floorY = 150;
        for (int x = 0; x <= 4; x++)
            for (int z = 0; z <= 4; z++) test.setBlock(x, floorY, z, Blocks.STONE);
        var feet = test.absolutePos(new BlockPos(0, floorY + 1, 0)).immutable();
        var camp = feet.east(2);
        var owner = new OverheadTest.Viewer(test, feet, "Miner");
        var other = new OverheadTest.Viewer(test, feet.east(4), "Bystander");
        var second = new OverheadTest.Viewer(test, feet.east(4).south(), "Visitor");
        var ownerId = owner.player.getUUID();
        var world = server.getWorldPath(LevelResource.ROOT);
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var dir = Files.createDirectory(world.resolve("mining-test"));
                var name = world.toAbsolutePath().normalize().getFileName();
                var config = Files.writeString(dir.resolve("bots.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000110","name":"MB-Dig",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(name, ID.value(), ownerId, camp.getX(), camp.getY(), camp.getZ()));
                Files.writeString(dir.resolve("policy.json"), """
                        {"allowedWorlds":["%s"],"allowedRegions":[{"world":"%s","dimension":"minecraft:overworld",
                        "min":[%d,%d,%d],"max":[%d,%d,%d]}],"deniedRegions":[]}
                        """.formatted(name, name, feet.getX(), feet.getY(), feet.getZ(),
                                feet.getX() + 4, feet.getY() + 2, feet.getZ() + 4));
                return SessionFixture.prepareSession(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        owner.fixture.whenActive(test, loaded, manager -> {
            owner.fixture.joinActive(ID);
            test.startSequence().thenWaitUntil(() -> test.assertTrue(manager.body(ID).isPresent(), "Joining"))
                    .thenExecuteAfter(3, () -> exercise(test, manager, owner, other, second, feet));
        });
    }

    private static void exercise(GameTestHelper test, SessionManager manager, OverheadTest.Viewer owner,
                                 OverheadTest.Viewer other, OverheadTest.Viewer second, BlockPos feet) {
        var root = feet.offset(2, 0, 3);
        var level = test.getLevel();
        for (int dx = -1; dx <= 2; dx++) level.setBlockAndUpdate(root.east(dx), Blocks.IRON_ORE.defaultBlockState());
        var slot = manager.task(ID).orElseThrow();
        var bot = manager.body(ID).orElseThrow();
        var pick = new ItemStack(Items.STONE_PICKAXE);
        var inventory = bot.getInventory();
        var id = bot.getUUID();
        PlayerBlockBreakEvents.BEFORE.register((l, p, pos, state, be) -> !p.getUUID().equals(id)
                || intercept == null || intercept.beforeBlockBreak(l, p, pos, state, be));
        PlayerBlockBreakEvents.AFTER.register((l, p, pos, state, be) -> {
            if (!p.getUUID().equals(id)) return;
            breaks++;
            if (ActionDriver.authorizedDrop((ServerPlayer) p, pos) != null) authorized++;
        });
        owner.fixture.defer(() -> intercept = null);
        Runnable start = () -> {
            owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(root));
            int accepted = MineBotCommand.dispatch(owner.player, "command mine MB-Dig iron 3");
            test.assertValueEqual(accepted, 1, owner.message);
            owner.player.setYRot(180);
        };
        var sequence = test.startSequence();
        hangingSpike(test, sequence, manager, owner, other, second, root);
        supplies(test, sequence, owner.player, bot, slot, root, start);
        sequence.thenExecute(() -> {
            inventory.clearContent();
            inventory.setItem(14, pick);
            start.run();
        }).thenWaitUntil(() -> test.assertTrue(GameTestApi.isSwinging(bot), slot.status()))
                .thenExecute(() -> MineBotCommand.dispatch(owner.player, "command stop MB-Dig"))
                .thenExecuteAfter(30, () -> {
                    test.assertValueEqual(breaks, 0, "Stopped dig completed later");
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Dig"), 0, "Resumed stop");
                    start.run();
                    level.setBlockAndUpdate(root.south(), Blocks.LAVA.defaultBlockState());
                }).thenExecuteAfter(2, () -> {
                    test.assertTrue(slot.active().isEmpty(), "Mined beside lava");
                    level.setBlockAndUpdate(root.south(), Blocks.AIR.defaultBlockState());
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Dig"), 0, "Resumed danger");
                });
        veto(test, sequence, start, slot, () -> {}, false);
        veto(test, sequence, start, slot, () -> MineBotCommand.dispatch(owner.player, "command stop MB-Dig"), true);
        veto(test, sequence, start, slot, () -> {
            level.removeBlock(root, false);
            level.setBlockAndUpdate(root, Blocks.IRON_ORE.defaultBlockState());
        }, true);
        veto(test, sequence, start, slot, () -> other.player.snapTo(Vec3.atBottomCenterOf(root.above()), 0, 0), true);
        sequence.thenExecute(() -> other.player.snapTo(Vec3.atBottomCenterOf(feet.east(4)), 0, 0));
        veto(test, sequence, start, slot, () -> other.player.snapTo(Vec3.atBottomCenterOf(root.west().above()), 0, 0), true);
        sequence.thenExecute(() -> {
            other.player.snapTo(Vec3.atBottomCenterOf(feet.east(4)), 0, 0);
            level.removeBlock(root.below(), false);
            intercept = (l, p, pos, state, be) -> {
                intercept = null;
                owner.literals.clear();
                other.literals.clear();
                other.player.snapTo(Vec3.atBottomCenterOf(root).add(0, 2.20, 0), 0, 0);
                other.player.setOnGround(false);
                other.player.setDeltaMovement(0, -0.22, 0);
                other.player.fallDistance = 1;
                return true;
            };
            start.run();
        }).thenWaitUntil(() -> test.assertTrue(intercept == null, slot.status()))
                .thenExecute(() -> {
                    test.assertTrue(level.getBlockState(root).is(Blocks.IRON_ORE), "Removed a falling player's landing");
                    test.assertValueEqual(pick.getDamageValue(), 0, "Wore the pick despite a falling player");
                    test.assertTrue(slot.active().isEmpty(), "Retained a dangerous mining order");
                    test.assertValueEqual(owner.literals.size(), 1, "Owner warnings " + owner.literals);
                    test.assertValueEqual(other.literals.size(), 1, "Landing warnings " + other.literals);
                    test.assertFalse(other.message.contains("Mined") || other.message.contains("Collected"), other.message);
                    other.player.setDeltaMovement(Vec3.ZERO);
                    other.player.setOnGround(true);
                    other.player.fallDistance = 0;
                    level.setBlockAndUpdate(root.below(), Blocks.STONE.defaultBlockState());
                });
        sequence.thenExecuteAfter(2, () -> {
            other.player.snapTo(Vec3.atBottomCenterOf(feet.east(4)), 0, 0);
            inventory.clearContent();
            start.run();
        }).thenWaitUntil(() -> test.assertTrue(slot.pause().isPresent(), slot.status()))
                .thenExecute(() -> {
                    inventory.setItem(0, pick);
                    test.assertTrue(slot.pause().orElseThrow().gaps().isEmpty(), "Missing pick");
                    other.player.snapTo(Vec3.atBottomCenterOf(root.above()), 0, 0);
                    int resumed = MineBotCommand.dispatch(owner.player, "command resume MB-Dig");
                    other.player.snapTo(Vec3.atBottomCenterOf(feet.east(4)), 0, 0);
                    test.assertValueEqual(resumed, 0, "Resumed underneath a player");
                    test.assertTrue(slot.pause().isEmpty() && slot.active().isEmpty(), "Kept a dangerous order");
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Dig"), 0, "Revived order");
                }).thenExecuteAfter(25, () -> {
                    test.assertValueEqual(breaks, 0, "Resumed when the player left");
                    test.assertValueEqual(pick.getDamageValue(), 0, "Used the replacement pick");
                });
        sequence.thenExecuteAfter(2, () -> {
            other.player.snapTo(Vec3.atBottomCenterOf(feet.east(4)), 0, 0);
            inventory.clearContent();
            inventory.setItem(14, pick);
            other.literals.clear();
            intercept = (l, p, pos, state, be) -> {
                other.player.snapTo(Vec3.atBottomCenterOf(root.north()), 0, 0);
                intercept = null;
                return true;
            };
            start.run();
        }).thenWaitUntil(() -> test.assertTrue(intercept == null, slot.status()))
                .thenExecuteAfter(4, () -> {
                    test.assertTrue(slot.active().isEmpty() && other.player.getHealth() == 20, "Missed crossing");
                    test.assertValueEqual(breaks, 0, "Unauthorized break");
                    test.assertValueEqual(pick.getDamageValue(), 0, "Unsuccessful dig damaged tool");
                    test.assertValueEqual(other.literals.size(), 1, "Bystander warnings");
                    other.player.snapTo(Vec3.atBottomCenterOf(feet.east(4)), 0, 0);
                    intercept = (l, p, pos, state, be) -> {
                        inventory.setSelectedItem(ItemStack.EMPTY);
                        intercept = null;
                        return true;
                    };
                    start.run();
                }).thenWaitUntil(() -> test.assertTrue(intercept == null, slot.status()))
                .thenExecuteAfter(2, () -> {
                    test.assertTrue(slot.pause().isPresent() && breaks == 0, "Tool lost just before effect");
                    inventory.setItem(14, pick);
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Dig"), 1, owner.message);
                    intercept = (l, p, pos, state, be) -> {
                        for (int i = 0; i < inventory.getNonEquipmentItems().size(); i++)
                            if (inventory.getItem(i).isEmpty()) inventory.setItem(i, new ItemStack(Items.DIRT, 64));
                        intercept = null;
                        return true;
                    };
                }).thenWaitUntil(() -> test.assertTrue(intercept == null, slot.status()))
                .thenExecuteAfter(2, () -> {
                    test.assertTrue(slot.pause().isPresent() && breaks == 0, "Bag filled just before effect");
                    inventory.setItem(15, ItemStack.EMPTY);
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Dig"), 1, owner.message);
                })
                .thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(slot.outcome().state(), Outcome.State.DONE, slot.status());
                    test.assertValueEqual(slot.outcome().completed(), 3, "Confirmed progress");
                    test.assertValueEqual(breaks, 3, "Clean breaks");
                    test.assertValueEqual(authorized, 3, "Confirmed survival drop scopes");
                    test.assertTrue(ActionDriver.authorizedDrop(bot, root) == null, "Leaked drop authority");
                    test.assertValueEqual(bot.getMainHandItem().getDamageValue(), 3, "Survival wear");
                    test.assertTrue(level.getBlockState(root.east(2)).is(Blocks.IRON_ORE), "Extra ore");
                    test.assertValueEqual(bot.getInventory().countItem(Items.RAW_IRON), 3, "Natural pickups");
                });
        approachAndSilk(test, sequence, owner.player, other.player, bot, slot, feet);
        overflow(test, sequence, owner, bot, slot, root, 4, true, false);
        overflow(test, sequence, owner, bot, slot, root, 5, false, false);
        overflow(test, sequence, owner, bot, slot, root, 6, false, true);
        miningModes(test, sequence, owner, bot, slot, root);
        sequence.thenSucceed();
    }

    private static void miningModes(GameTestHelper test, GameTestSequence sequence, OverheadTest.Viewer owner,
                                    ServerPlayer bot, TaskSlot slot, BlockPos root) {
        var level = bot.level();
        var inventory = bot.getInventory();
        var ordinary = new ItemStack(Items.STONE_PICKAXE);
        var permitted = ordinary.copy();
        permitted.set(DataComponents.CAN_BREAK, AdventureModePredicate.CODEC.parse(
                bot.registryAccess().createSerializationContext(JsonOps.INSTANCE),
                JsonParser.parseString("""
                        [{"blocks":"minecraft:iron_ore"}]
                        """)).getOrThrow());
        var failures = new ArrayList<String>();
        Runnable issue = () -> {
            bot.snapTo(Vec3.atBottomCenterOf(root.north(3)), 0, 0);
            bot.setOnGround(true);
            owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(root));
            owner.literals.clear();
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command mine MB-Dig iron 1"), 1, owner.message);
        };
        sequence.thenExecute(() -> {
            for (var item : level.getEntitiesOfClass(ItemEntity.class, new AABB(root).inflate(4))) item.discard();
            level.setBlockAndUpdate(root, Blocks.IRON_ORE.defaultBlockState());
            inventory.clearContent();
            inventory.setSelectedSlot(0);
            inventory.setSelectedItem(ordinary);
            bot.setGameMode(GameType.ADVENTURE);
        }).thenExecuteAfter(2, issue).thenExecuteAfter(4, () -> {
            test.assertTrue(level.getBlockState(root).is(Blocks.IRON_ORE) && ordinary.getDamageValue() == 0
                    && slot.active().isEmpty(), "Adventure mining bypassed CanBreak");
            if (owner.literals.stream().noneMatch(s -> s.contains("Adventure") || s.contains("冒险")))
                failures.add("No Adventure restriction feedback " + owner.literals);
            inventory.setSelectedItem(ItemStack.EMPTY);
            issue.run();
        }).thenExecuteAfter(4, () -> {
            test.assertTrue(slot.pause().isPresent(), "No pause for a missing Adventure pick");
            inventory.setSelectedItem(ordinary);
            owner.literals.clear();
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Dig"), 0, owner.message);
            test.assertTrue(slot.pause().isEmpty() && slot.active().isEmpty()
                    && level.getBlockState(root).is(Blocks.IRON_ORE) && ordinary.getDamageValue() == 0
                    && owner.literals.stream().anyMatch(s -> s.contains("Adventure") || s.contains("冒险")),
                    "Resume with an unauthorized pick must explain Adventure restrictions " + owner.literals);
            inventory.setSelectedItem(ItemStack.EMPTY);
            issue.run();
        }).thenExecuteAfter(4, () -> {
            test.assertTrue(slot.pause().isPresent(), "Expected a fresh Adventure supply pause");
            inventory.setSelectedItem(ordinary);
            inventory.setItem(1, permitted);
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Dig"), 1, owner.message);
        }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status())).thenExecute(() -> {
            if (!level.getBlockState(root).isAir() || slot.outcome().state() != Outcome.State.DONE
                    || permitted.getDamageValue() != 1 || ordinary.getDamageValue() != 0)
                failures.add("Did not select permitted Adventure pick " + owner.literals);
            bot.setGameMode(GameType.CREATIVE);
            bot.snapTo(Vec3.atBottomCenterOf(root.north(3)), 0, 0);
            for (var item : level.getEntitiesOfClass(ItemEntity.class, new AABB(root).inflate(4))) item.discard();
            level.setBlockAndUpdate(root, Blocks.IRON_ORE.defaultBlockState());
            for (int i = 0; i < inventory.getNonEquipmentItems().size(); i++)
                inventory.setItem(i, new ItemStack(Items.DIRT, 64));
            inventory.setSelectedSlot(0);
            inventory.setSelectedItem(ordinary);
        }).thenExecuteAfter(2, issue).thenWaitUntil(() ->
                test.assertTrue(slot.active().isEmpty() || slot.pause().isPresent(), slot.status()))
                .thenExecute(() -> {
                    if (!level.getBlockState(root).isAir() || slot.outcome().state() != Outcome.State.DONE
                            || ordinary.getDamageValue() != 0 || inventory.countItem(Items.RAW_IRON) != 0
                            || !level.getEntitiesOfClass(ItemEntity.class, new AABB(root).inflate(4)).isEmpty()
                            || owner.literals.stream().noneMatch(s -> s.contains("Mined 1 of 1. Collected 0 items.")))
                        failures.add("Creative mining with full inventory " + owner.literals);
                    bot.setGameMode(GameType.SURVIVAL);
                    test.assertTrue(failures.isEmpty(), "Mining modes " + failures);
                });
    }

    private static void hangingSpike(GameTestHelper test, GameTestSequence sequence, SessionManager manager,
                                     OverheadTest.Viewer owner, OverheadTest.Viewer other,
                                     OverheadTest.Viewer second, BlockPos ore) {
        var level = test.getLevel();
        var slot = manager.task(ID).orElseThrow();
        var bot = manager.body(ID).orElseThrow();
        var pick = new ItemStack(Items.STONE_PICKAXE);
        var spike = Blocks.POINTED_DRIPSTONE.defaultBlockState()
                .setValue(BlockStateProperties.VERTICAL_DIRECTION, Direction.DOWN);
        var home = bot.position();
        var visitorHome = other.player.position();
        var failures = new ArrayList<String>();
        Runnable issue = () -> {
            owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
            other.literals.clear();
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command mine MB-Dig iron 1"), 1, owner.message);
            owner.literals.clear();
        };
        BiConsumer<String, Boolean> check = (name, warn) -> {
            if (slot.active().isPresent() || slot.pause().isPresent()) failures.add(name + " live mining ticket");
            if (owner.literals.size() != 1 || !owner.literals.getFirst().contains("fall")
                    || !owner.literals.getFirst().contains("Mined 0"))
                failures.add(name + " owner warnings " + owner.literals);
            if (!other.literals.equals(warn ? List.of("Watch out! a hanging spike could fall.") : List.of()))
                failures.add(name + " visitor warnings " + other.literals);
            test.assertTrue(level.getBlockState(ore).is(Blocks.IRON_ORE), name + " removed ore");
            test.assertTrue(breaks == 0 && pick.getDamageValue() == 0 && bot.getHealth() == 20
                    && owner.player.getHealth() == 20 && other.player.getHealth() == 20, name + " damage");
        };
        sequence.thenExecute(() -> {
            bot.getInventory().setSelectedItem(pick);
            for (int i = -1; i <= 2; i++)
                for (int dy = 1; dy <= 10; dy++) level.removeBlock(ore.north(i).below(dy), false);
            for (int i = -1; i <= 2; i++)
                for (int dy = 1; dy <= 10; dy++) level.removeBlock(ore.west().north(i).below(dy), false);
            for (int i = 1; i <= 8; i++) {
                level.removeBlock(ore.east(i).below(7), false);
                level.removeBlock(ore.east(i).below(8), false);
            }
            level.removeBlock(ore.east().below(9), false);
            level.removeBlock(ore.east().below(10), false);
            level.setBlockAndUpdate(ore.below(), spike);
            test.assertTrue(manager.workZone().permits(ID, ore), "Ore not permitted");
            test.assertFalse(manager.workZone().permits(ID, ore.below()), "Spike permitted");
            test.assertTrue(spike.getFluidState().isEmpty(), "Waterlogged spike");
        });

        var ledge = Vec3.atBottomCenterOf(ore.north(2).below(4));
        var shallow = Vec3.atBottomCenterOf(ore.below(8));
        var deep = Vec3.atBottomCenterOf(ore.below(10));
        var wall = ore.north().below(5);
        enum Motion { STILL, WALK_IN, DIAGONAL, STAY_IN_RANGE, LEAVE_RANGE }
        record Shaft(String name, Vec3 body, Vec3 visitor, BlockPos barrier, Motion motion, boolean warn) {}
        for (var shaft : List.of(
                new Shaft("depth 8", ledge, shallow, null, Motion.STILL, true),
                new Shaft("depth 10", ledge, deep, null, Motion.STILL, true),
                new Shaft("radius 8", shallow.add(8, 0, 0), shallow, null, Motion.STILL, true),
                new Shaft("radius 8.01", shallow.add(8.01, 0, 0), shallow, null, Motion.STILL, false),
                new Shaft("hidden", ledge, deep, wall, Motion.STILL, false),
                new Shaft("beside shaft", ledge, deep.add(1, 0, 0), null, Motion.STILL, false),
                new Shaft("walking in", ledge, deep.add(1, 0, 0), null, Motion.WALK_IN, true),
                // Moving northwest, the body leaves X after .05 blocks. Z enters after .12 or .02.
                new Shaft("diagonal miss", ledge, deep.add(-.75, 0, .92), null, Motion.DIAGONAL, false),
                new Shaft("diagonal crossing", ledge, deep.add(-.75, 0, .82), null, Motion.DIAGONAL, true),
                new Shaft("solid floor", ledge, deep, ore.below(3), Motion.STILL, false),
                new Shaft("stayed near", shallow.add(8, 0, 0), shallow, null, Motion.STAY_IN_RANGE, true),
                new Shaft("moved away", shallow.add(8, 0, 0), shallow, null, Motion.LEAVE_RANGE, false))) {
            var footing = BlockPos.containing(shaft.body()).below();
            var landing = BlockPos.containing(shaft.visitor()).below();
            boolean cleared = shaft.motion() == Motion.STAY_IN_RANGE || shaft.motion() == Motion.LEAVE_RANGE;
            sequence.thenExecute(() -> {
                level.setBlockAndUpdate(footing, Blocks.STONE.defaultBlockState());
                level.setBlockAndUpdate(landing, Blocks.STONE.defaultBlockState());
                if (shaft.barrier() != null) level.setBlockAndUpdate(shaft.barrier(), Blocks.STONE.defaultBlockState());
                bot.snapTo(shaft.body(), 0, 0);
                bot.setOnGround(true);
                other.player.snapTo(shaft.visitor(), 0, 0);
                other.player.setOnGround(true);
                if (shaft.motion() == Motion.DIAGONAL) other.player.setDeltaMovement(-.18, 0, -.18);
                else other.player.setDeltaMovement(shaft.motion() == Motion.WALK_IN ? -0.4 : 0, 0, 0);
                test.assertValueEqual(bot.hasLineOfSight(other.player), !wall.equals(shaft.barrier()), shaft.name());
                test.assertFalse(ActionGuard.visibleHostile(bot), shaft.name() + " has an unrelated hostile near the shaft");
                issue.run();
                if (cleared) {
                    // Leave only the issue-time risk, then cross the radius before its warning is sent.
                    test.assertTrue(other.literals.isEmpty(), "Already warned at issue");
                    level.removeBlock(ore.below(), false);
                    boolean stays = shaft.motion() == Motion.STAY_IN_RANGE;
                    other.player.snapTo(shallow.add(stays ? 0.01 : -0.01, 0, 0), 0, 0);
                    test.assertTrue(bot.hasLineOfSight(other.player), shaft.name() + " lost sight");
                    test.assertValueEqual(bot.distanceToSqr(other.player) <= 64, stays, shaft.name());
                }
            }).thenExecuteAfter(2, () -> {
                check.accept(shaft.name(), shaft.warn());
                test.assertTrue(cleared ? level.getBlockState(ore.below()).isAir()
                        : level.getBlockState(ore.below()).equals(spike), shaft.name() + " changed spike");
                if (GameTestApi.isSwinging(bot)) failures.add(shaft.name() + " started digging");
                manager.stop(owner.player.getUUID(), ID);
                if (cleared) level.setBlockAndUpdate(ore.below(), spike);
                if (shaft.barrier() != null) level.removeBlock(shaft.barrier(), false);
                level.removeBlock(footing, false);
                level.removeBlock(landing, false);
            });
        }
        adjacentHazards(test, sequence, manager, owner, other, second, ore, spike, pick, failures);
        sequence.thenExecute(() -> {
            bot.snapTo(home, 0, 0);
            bot.setOnGround(true);
            level.setBlockAndUpdate(ore.below(8), Blocks.STONE.defaultBlockState());
            other.player.snapTo(Vec3.atBottomCenterOf(ore.below(7)), 0, 0);
            other.player.setOnGround(true);
            level.removeBlock(ore.below(), false);
        }).thenExecuteAfter(12, () -> {
            intercept = (l, p, pos, state, be) -> {
                intercept = null;
                level.setBlockAndUpdate(ore.below(), spike);
                return true;
            };
            issue.run();
        }).thenWaitUntil(() -> test.assertTrue(intercept == null, slot.status()))
                .thenExecuteAfter(2, () -> {
                    check.accept("break callback", true);
                    test.assertTrue(level.getBlockState(ore.below()).equals(spike), "Unseated a stalactite");
                    test.assertTrue(failures.isEmpty(), "Hanging spike checks " + failures);
                    level.removeBlock(ore.below(), false);
                }).thenExecuteAfter(32, () -> {
                    test.assertTrue(slot.active().isEmpty() && breaks == 0 && pick.getDamageValue() == 0
                            && bot.getInventory().countItem(Items.RAW_IRON) == 0 && other.player.getHealth() == 20,
                            "Restart, damage or unauthorized pickup");
                    other.player.snapTo(visitorHome, 0, 0);
                    for (int i = -1; i <= 2; i++) level.setBlockAndUpdate(ore.north(i).below(), Blocks.STONE.defaultBlockState());
                    level.removeBlock(ore.below(8), false);
                });
    }

    private static void adjacentHazards(GameTestHelper test, GameTestSequence sequence, SessionManager manager,
                                        OverheadTest.Viewer owner, OverheadTest.Viewer first,
                                        OverheadTest.Viewer second, BlockPos ore, BlockState spike,
                                        ItemStack pick, List<String> failures) {
        var level = test.getLevel();
        var slot = manager.task(ID).orElseThrow();
        var bot = manager.body(ID).orElseThrow();
        var next = ore.west();
        var ledge = ore.north(2).below(4);
        var landing = ore.below(8);
        var spikeReason = "a hanging spike could fall";
        var sandReason = "a block or liquid could fall";
        enum Case { PENDING_EMPTY_FIRST, ACTIVE, OVERLAP, SPIKE_THEN_SAND, SAND_THEN_SPIKE, PAUSED }
        for (var sample : Case.values()) {
            boolean pending = sample == Case.PENDING_EMPTY_FIRST;
            boolean paused = sample == Case.PAUSED;
            boolean sandFirst = sample == Case.SAND_THEN_SPIKE;
            boolean sandSecond = sample == Case.SPIKE_THEN_SAND;
            var firstHazard = sandFirst ? ore.above() : ore.below();
            var secondHazard = sandSecond ? next.above() : next.below();
            // At depth four both players are near the sand, but only the second is under the spike.
            var firstFeet = pending ? landing.south() : sandFirst ? ore.below(4) : landing;
            var secondFeet = next.below(sandFirst ? 4 : sandSecond ? 3 : 8);
            var firstReason = sandFirst ? sandReason : spikeReason;
            var secondReason = sandSecond ? sandReason : spikeReason;
            Runnable hazards = () -> {
                level.setBlockAndUpdate(firstHazard, sandFirst ? Blocks.SAND.defaultBlockState() : spike);
                level.setBlockAndUpdate(secondHazard, sandSecond ? Blocks.SAND.defaultBlockState() : spike);
            };
            sequence.thenExecute(() -> {
                level.removeBlock(ore.below(), false);
                for (var feet : List.of(ledge, firstFeet, secondFeet))
                    level.setBlockAndUpdate(feet.below(), Blocks.STONE.defaultBlockState());
                bot.snapTo(Vec3.atBottomCenterOf(ledge), 0, 0);
                bot.setOnGround(true);
                bot.getInventory().setSelectedItem(paused ? ItemStack.EMPTY : pick);
                first.player.snapTo(Vec3.atBottomCenterOf(firstFeet).add(sample == Case.OVERLAP ? -.4 : 0, 0, 0), 0, 0);
                second.player.snapTo(Vec3.atBottomCenterOf(secondFeet).add(-.2, 0, 0), 0, 0);
                for (var viewer : List.of(first, second)) {
                    viewer.player.setOnGround(true);
                    viewer.player.setDeltaMovement(Vec3.ZERO);
                    test.assertTrue(bot.hasLineOfSight(viewer.player) && bot.distanceToSqr(viewer.player) <= 64,
                            sample + " " + viewer.player.getName().getString() + " not visible");
                    viewer.literals.clear();
                }
                owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
                if (pending) {
                    hazards.run();
                    var lock = manager.watch().lockIron(owner.player, slot.begin(UUID.randomUUID()), 2).orElseThrow();
                    test.assertValueEqual(lock.positions(), List.of(ore, next), "Pending vein");
                    level.removeBlock(ore.below(), false); // Only the issue-time veto remains on the empty column.
                } else {
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command mine MB-Dig iron 2"), 1, owner.message);
                    if (!paused) hazards.run();
                }
                owner.literals.clear();
            });
            if (paused) sequence.thenExecuteAfter(2, () -> {
                test.assertTrue(slot.pause().isPresent(), slot.status());
                owner.literals.clear();
                hazards.run();
            });
            sequence.thenExecuteAfter(2, () -> {
                if (!first.literals.equals(pending ? List.of() : List.of("Watch out! " + firstReason + ".")))
                    failures.add(sample + " first " + first.literals);
                if (!second.literals.equals(List.of("Watch out! " + secondReason + ".")))
                    failures.add(sample + " second " + second.literals);
                if (owner.literals.size() != 1 || !owner.literals.getFirst().contains(firstReason)
                        || !owner.literals.getFirst().contains(pending ? "stopped checking" : "Mined 0 of 2. Collected 0 items."))
                    failures.add(sample + " owner " + owner.literals);
                test.assertTrue(slot.pending().isEmpty() && slot.active().isEmpty() && slot.pause().isEmpty()
                        && !GameTestApi.isSwinging(bot) && breaks == 0 && pick.getDamageValue() == 0
                        && level.getBlockState(ore).is(Blocks.IRON_ORE) && level.getBlockState(next).is(Blocks.IRON_ORE),
                        sample + " unsafe task survived or changed the world");
                level.removeBlock(firstHazard, false);
                level.removeBlock(secondHazard, false);
                for (var feet : List.of(ledge, firstFeet, secondFeet)) level.removeBlock(feet.below(), false);
                bot.getInventory().setSelectedItem(pick);
            });
        }
        sequence.thenExecute(() -> {
            second.player.setGameMode(GameType.SPECTATOR);
            for (int i = -1; i <= 2; i++) level.setBlockAndUpdate(next.north(i).below(), Blocks.STONE.defaultBlockState());
        });
    }

    private static void overflow(GameTestHelper test, GameTestSequence sequence, OverheadTest.Viewer owner,
                                 ServerPlayer bot, TaskSlot slot, BlockPos root, int previous,
                                 boolean capped, boolean silk) {
        var level = bot.level();
        var inventory = bot.getInventory();
        sequence.thenExecute(() -> {
            bot.snapTo(Vec3.atBottomCenterOf(root.north(3)), 0, 0);
            bot.setOnGround(true);
            for (var item : level.getEntitiesOfClass(ItemEntity.class, new AABB(root).inflate(4))) item.discard();
            for (int i = 0; i < inventory.getNonEquipmentItems().size(); i++)
                inventory.setItem(i, new ItemStack(Items.DIRT, 64));
            inventory.setSelectedSlot(0);
            var pick = new ItemStack(Items.STONE_PICKAXE);
            var ench = bot.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
            if (silk) pick.enchant(ench.getOrThrow(Enchantments.SILK_TOUCH), 1);
            else if (!capped) pick.enchant(ench.getOrThrow(Enchantments.FORTUNE), 3);
            inventory.setSelectedItem(pick);
            inventory.setItem(1, silk ? ItemStack.EMPTY : new ItemStack(Items.RAW_IRON, capped ? 63 : 60));
            level.setBlockAndUpdate(root, Blocks.IRON_ORE.defaultBlockState());
            level.setBlockAndUpdate(root.west(), Blocks.DEEPSLATE_IRON_ORE.defaultBlockState());
            for (int dx = 0; dx <= 1; dx++)
                level.setBlockAndUpdate(root.west(dx).above(), (capped ? Blocks.STONE : Blocks.AIR).defaultBlockState());
            owner.literals.clear();
            owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(root));
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command mine MB-Dig iron 2"), 1, owner.message);
        }).thenWaitUntil(() -> test.assertTrue(breaks > previous, slot.status()))
                .thenExecuteAfter(2, () -> {
                    var drops = level.getEntitiesOfClass(ItemEntity.class, new AABB(root).inflate(2));
                    test.assertTrue(!drops.isEmpty(), "No first drop");
                    if (!capped) drops.forEach(ItemEntity::setNeverPickUp);
                }).thenExecuteAfter(65, () -> {
                    test.assertValueEqual(breaks, previous + 1, "Reused space for uncollected drops");
                    test.assertTrue(level.getBlockState(root.west()).is(Blocks.DEEPSLATE_IRON_ORE), "Second ore lost");
                    if (capped) {
                        test.assertValueEqual(inventory.countItem(Items.RAW_IRON), 63, "Forced collection");
                        test.assertTrue(owner.literals.stream().anyMatch(text -> text.contains("drops")), "No pickup warning");
                    }
                    var pause = slot.pause().orElseThrow();
                    test.assertTrue(pause.gaps().containsKey(Needs.Kind.SPACE), "Missed drops did not reserve space");
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Dig"), 0, "Reused reserve");
                    inventory.setItem(2, ItemStack.EMPTY);
                    test.assertTrue(pause.gaps().isEmpty(), "Extra capacity not recognized");
                    MineBotCommand.dispatch(owner.player, "command stop MB-Dig");
                });
    }

    private static void approachAndSilk(GameTestHelper test, GameTestSequence sequence, ServerPlayer owner,
                                        ServerPlayer other, ServerPlayer bot, TaskSlot slot, BlockPos feet) {
        // Leave floor on every side for the vanilla drop's random launch.
        var far = feet.offset(1, 0, 3);
        sequence.thenExecute(() -> {
            other.snapTo(Vec3.atBottomCenterOf(feet.offset(4, 0, 2)), 0, 0);
            bot.snapTo(Vec3.atBottomCenterOf(feet.east(4)).add(0.15, 0, -0.15), 0, 0);
            bot.setOnGround(true);
            bot.getInventory().clearContent();
            var ench = bot.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
            var pick = new ItemStack(Items.DIAMOND_PICKAXE);
            pick.enchant(ench.getOrThrow(Enchantments.SILK_TOUCH), 1);
            pick.enchant(ench.getOrThrow(Enchantments.EFFICIENCY), 15);
            bot.getInventory().setSelectedItem(pick);
            test.getLevel().setBlockAndUpdate(far, Blocks.DEEPSLATE_IRON_ORE.defaultBlockState());
            double reach = Math.min(5, bot.blockInteractionRange());
            test.assertTrue(bot.getEyePosition().distanceToSqr(Vec3.atCenterOf(far)) > reach * reach,
                    "Silk ore must start out of mining reach");
            owner.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(far));
            test.assertValueEqual(MineBotCommand.dispatch(owner, "command mine MB-Dig iron 1"), 1, "Distant mining");
        }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(slot.outcome().state(), Outcome.State.DONE, slot.status());
                    test.assertValueEqual(breaks, 4, "Instant survival break");
                    int count = bot.getInventory().countItem(Items.DEEPSLATE_IRON_ORE);
                    test.assertValueEqual(count, 1, count == 1 ? "Silk pickup" : silkPickupDetails(bot, slot, far));
                });
    }

    private static String silkPickupDetails(ServerPlayer bot, TaskSlot slot, BlockPos ore) {
        var origin = Vec3.atBottomCenterOf(ore);
        var drops = bot.level().getEntitiesOfClass(ItemEntity.class, new AABB(ore).inflate(3, 12, 3));
        return "Silk pickup " + slot.status() + " bot offset=" + bot.position().subtract(origin)
                + " nearby=" + drops.size() + " " + drops.stream().map(drop ->
                drop.getItem().getCount() + "x " + drop.getItem().getItem()
                        + " offset=" + drop.position().subtract(origin) + " velocity=" + drop.getDeltaMovement()
                        + " age=" + drop.getAge() + " delayed=" + drop.hasPickUpDelay()).toList();
    }

    private static void veto(GameTestHelper test, GameTestSequence sequence, Runnable start, TaskSlot slot,
                             Runnable action, boolean allowed) {
        sequence.thenExecute(() -> {
            intercept = (l, p, pos, state, be) -> {
                intercept = null;
                action.run();
                return allowed;
            };
            start.run();
        }).thenWaitUntil(() -> test.assertTrue(intercept == null, slot.status()))
                .thenExecuteAfter(2, () -> test.assertTrue(slot.active().isEmpty() && breaks == 0, "Veto failed"));
    }

    private static void supplies(GameTestHelper test, GameTestSequence sequence, ServerPlayer owner,
                                 ServerPlayer bot, TaskSlot slot, BlockPos root, Runnable start) {
        var inventory = bot.getInventory();
        var enchantments = bot.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        var fortune = new ItemStack(Items.IRON_PICKAXE);
        fortune.enchant(enchantments.getOrThrow(Enchantments.FORTUNE), 3);
        var silk = new ItemStack(Items.DIAMOND_PICKAXE);
        silk.enchant(enchantments.getOrThrow(Enchantments.SILK_TOUCH), 1);
        sequence.thenExecute(() -> {
            inventory.setItem(0, new ItemStack(Items.WOODEN_PICKAXE));
            start.run();
        }).thenExecuteAfter(2, () -> {
            var pause = slot.pause().orElseThrow();
            test.assertTrue(pause.gaps().containsKey(Needs.Kind.PICKAXE), "Unsuitable pick");
            for (int i = 1; i < inventory.getNonEquipmentItems().size(); i++)
                inventory.setItem(i, new ItemStack(Items.DIRT, 64));
            inventory.setItem(0, fortune);
            inventory.setItem(1, new ItemStack(Items.RAW_IRON, 61));
            test.assertTrue(pause.gaps().containsKey(Needs.Kind.SPACE), "Fortune III needs four");
            test.assertValueEqual(MineBotCommand.dispatch(owner, "command resume MB-Dig"), 0, "Partial capacity");
            inventory.setItem(1, new ItemStack(Items.RAW_IRON, 60));
            test.assertTrue(pause.gaps().isEmpty(), "Four raw iron should fit");
            inventory.setItem(0, silk);
            test.assertTrue(pause.gaps().containsKey(Needs.Kind.SPACE), "Silk Touch cannot stack raw iron");
            inventory.setItem(1, new ItemStack(Items.DEEPSLATE_IRON_ORE, 30));
            test.assertTrue(pause.gaps().containsKey(Needs.Kind.SPACE), "Wrong ore type");
            inventory.setItem(1, new ItemStack(Items.IRON_ORE, 63));
        }).thenExecuteAfter(5, () -> {
            test.assertTrue(slot.pause().orElseThrow().gaps().isEmpty() && !GameTestApi.isSwinging(bot), "Ready dug early");
            bot.level().removeBlock(root.west(), false);
            bot.level().setBlockAndUpdate(root.west(), Blocks.IRON_ORE.defaultBlockState());
            test.assertValueEqual(MineBotCommand.dispatch(owner, "command resume MB-Dig"), 0, "Resumed with a stale vein");
        });
    }
}
