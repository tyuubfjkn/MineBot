package dev.minebot;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import dev.minebot.OverheadTest.Viewer;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.MineBotCommand;
import dev.minebot.task.Outcome.State;
import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.item.AdventureModePredicate;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public final class BridgeTest {
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000120"));
    private static Supplier<InteractionResult> callback;

    @GameTest(environment = "minebot-gametest:bridge", maxTicks = 1500)
    public void confirmLatestOnly(GameTestHelper test) throws ReflectiveOperationException {
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        // Keep the second bridge cell (the falling sand case) just across a chunk boundary.
        int offset = 8 - (test.absolutePos(new BlockPos(0, 45, 2)).getX() & 15);
        for (int x = 0; x <= 6; x++)
            for (int z = 0; z <= 4; z++) test.setBlock(x + offset, 44, z, Blocks.STONE);
        var camp = test.absolutePos(new BlockPos(offset, 45, 2)).immutable();
        var lip = camp.east(6).below();
        var owner = new Viewer(test, camp.east(4), "Builder");
        var other = new Viewer(test, camp.north(2), "Watcher");
        var ownerId = owner.player.getUUID();
        var world = server.getWorldPath(LevelResource.ROOT);
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var dir = Files.createDirectory(world.resolve("bridge-test"));
                var name = world.toAbsolutePath().normalize().getFileName();
                var config = Files.writeString(dir.resolve("bots.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000120","name":"MB-Span",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(name, ID.value(), ownerId, camp.getX(), camp.getY(), camp.getZ()));
                Files.writeString(dir.resolve("policy.json"), """
                        {"allowedWorlds":["%s"],"allowedRegions":[{"world":"%s","dimension":"minecraft:overworld",
                        "min":[%d,%d,%d],"max":[%d,%d,%d]}],"deniedRegions":[]}
                        """.formatted(name, name, lip.getX(), lip.getY(), lip.getZ(),
                                lip.getX() + 5, lip.getY() + 2, lip.getZ()));
                return SessionFixture.prepareSession(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        owner.fixture.whenActive(test, loaded, manager -> {
            owner.fixture.loadCourse(test, camp.north(2), lip.east(5).south(2))
                    .thenExecuteAfter(1, () -> owner.fixture.joinActive(ID))
                    .thenWaitUntil(() -> test.assertTrue(manager.body(ID).isPresent(), "Joining"))
                    .thenExecuteAfter(3, () -> exercise(test, manager, owner, other, lip));
        });
    }

    private static void command(GameTestHelper test, Viewer owner, String message, int expected) {
        int actual = MineBotCommand.dispatch(owner.player, message);
        test.assertValueEqual(actual, expected, message + " -> " + owner.message);
    }

    private static void exercise(GameTestHelper test, SessionManager manager, Viewer owner, Viewer other, BlockPos lip) {
        var slot = manager.task(ID).orElseThrow();
        var bot = manager.body(ID).orElseThrow();
        var inventory = bot.getInventory();
        int[] uses = {0};
        boolean[] validRays = {true};
        owner.fixture.defer(() -> callback = null);
        var id = bot.getUUID();
        UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            if (player.getUUID().equals(id)) {
                uses[0]++;
                var ray = player.pick(4.5, 1, true);
                validRays[0] &= hand == InteractionHand.MAIN_HAND && player.isShiftKeyDown() && player.isCrouching()
                        && player.getMainHandItem().is(Items.COBBLESTONE)
                        && hit.getDirection() == Direction.EAST && ray instanceof BlockHitResult block
                        && block.getDirection() == Direction.EAST && hit.getBlockPos().equals(block.getBlockPos());
                if (callback != null) {
                    var action = callback;
                    callback = null;
                    return action.get();
                }
            }
            return InteractionResult.PASS;
        });
        inventory.setItem(14, new ItemStack(Items.COBBLESTONE, 2));
        owner.player.snapTo(Vec3.atBottomCenterOf(lip.above()).add(-2.25, 0, 0), -90, 36);
        command(test, owner, "command bridge MB-Span 5", 1);
        var sequence = test.startSequence();
        sequence.thenExecuteAfter(8, () -> {
            test.assertTrue(other.text.endsWith("Need 3 cobblestone"), other.text);
            inventory.setItem(15, new ItemStack(Items.COBBLESTONE, 2));
        }).thenExecuteAfter(8, () -> {
            test.assertTrue(other.text.endsWith("Need 1 cobblestone"), other.text);
            command(test, owner, "command resume MB-Span", 0);
            inventory.setItem(16, new ItemStack(Items.COBBLESTONE));
        }).thenExecuteAfter(8, () -> {
            test.assertTrue(other.text.endsWith("Ready"), other.text);
            command(test, owner, "command confirm MB-Span", 0);
            command(test, owner, "command resume MB-Span", 1);
            test.assertTrue(owner.message.contains("5 cobblestone") && owner.message.contains("/minebot command confirm MB-Span")
                    && !owner.message.endsWith(".."), owner.message);
            command(test, owner, "bot status MB-Span", 1);
            test.assertTrue(owner.message.contains("Awaiting confirmation") && owner.message.contains("Bridge 0/5"),
                    owner.message);
        }).thenExecuteAfter(10, () -> {
            test.assertValueEqual(slot.outcome().state(), State.AWAIT_CONFIRM, slot.status());
            test.assertValueEqual(uses[0], 0, "Used on refill");
            var refill = manager.stats().snapshot();
            test.assertValueEqual(refill.orders().attempts(), 1L, "Refill created another order");
            test.assertValueEqual(refill.orders().pending(), 1L, "Preview ended the order");
            test.assertValueEqual(refill.firstActionNanos().total(), 0L, "Preview reported as an input");
            command(test, owner, "command stop MB-Span", 1);
            command(test, owner, "command confirm MB-Span", 0);
            inventory.clearContent();
            var pending = slot.begin(UUID.randomUUID());
            refusedPreview(test, owner, 3);
            test.assertTrue(slot.pending().filter(pending::equals).isPresent(), "Discarded pending request");
            slot.reject(pending);
            command(test, owner, "command follow MB-Span", 1);
            var following = slot.active().orElseThrow();
            refusedPreview(test, owner, 3);
            test.assertTrue(slot.isCurrent(following), "Missing cobblestone displaced follow");
            inventory.setItem(14, new ItemStack(Items.COBBLESTONE, 3));
            command(test, owner, "command bridge MB-Span 3", 1);
            var preview = slot.active().orElseThrow();
            refusedPreview(test, owner, 5);
            test.assertTrue(slot.active().filter(preview::equals).isPresent(), "Displaced a valid preview");
            test.assertValueEqual(slot.outcome().state(), State.AWAIT_CONFIRM, slot.status());
            command(test, other, "command confirm MB-Span", 0);
        }).thenExecuteAfter(30, () -> {
            test.assertValueEqual(inventory.countItem(Items.COBBLESTONE), 3, "Spent before confirmation");
            test.getLevel().setBlockAndUpdate(lip.east(3), Blocks.CHEST.defaultBlockState());
            command(test, owner, "command confirm MB-Span", 0);
            test.getLevel().removeBlock(lip.east(3), false);
            command(test, owner, "command confirm MB-Span", 0);
            test.assertValueEqual(inventory.countItem(Items.COBBLESTONE), 3, "Spent on rejection");
            command(test, owner, "command bridge MB-Span 3", 1);
            test.getLevel().removeBlock(lip, false);
            test.getLevel().setBlockAndUpdate(lip, Blocks.STONE.defaultBlockState());
            command(test, owner, "command confirm MB-Span", 0);
            command(test, owner, "command bridge MB-Span 3", 1);
            command(test, owner, "command confirm MB-Span", 1);
        }).thenWaitUntil(() -> test.assertTrue(bot.getX() > lip.getX() - 5, "Approach " + slot.status()))
                .thenExecute(() -> command(test, owner, "command stop MB-Span", 1));
        sequence.thenExecuteAfter(8, () -> {
            test.assertTrue(bot.zza == 0 && bot.getX() < lip.getX() && uses[0] == 0, "Continued approach");
            command(test, owner, "command bridge MB-Span 3", 1);
            owner.player.setYRot(90);
            command(test, owner, "command confirm MB-Span", 1);
            command(test, owner, "command confirm MB-Span", 0);
        }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(slot.outcome().state(), State.DONE, slot.status() + " at " + bot.position());
                    for (int i = 1; i <= 3; i++)
                        test.assertTrue(bot.level().getBlockState(lip.east(i)).is(Blocks.COBBLESTONE), "Missing " + i);
                    test.assertValueEqual(inventory.countItem(Items.COBBLESTONE), 0, "Survival consumption");
                    test.assertValueEqual(uses[0], 3, "Actual use count");
                    test.assertValueEqual(manager.stats().snapshot().firstActionNanos().total(), 2L,
                            "Interrupted walk and successful bridge should each have one first input");
                });
        var course = new Course(test, manager, sequence, owner, other, bot, lip);
        course.abort();
        course.veto(() -> InteractionResult.FAIL);
        course.veto(() -> {
            MineBotCommand.dispatch(owner.player, "command stop MB-Span");
            return InteractionResult.PASS;
        });
        course.veto(() -> {
            inventory.setSelectedSlot(7);
            return InteractionResult.PASS;
        });
        course.veto(() -> {
            other.player.snapTo(Vec3.atBottomCenterOf(lip.east().above()), 0, 0);
            return InteractionResult.PASS;
        });
        course.shaft();
        course.occupiedWhilePaused();
        course.pauseAndResume();
        course.loseLastStackAtEdge();
        course.adventure();
        for (int length : new int[]{1, 2, 4, 5}) course.complete(length);
        sequence.thenExecute(() -> test.assertTrue(validRays[0], "Expected crouching survival use on a real side ray"))
                .thenSucceed();
    }

    private static void refusedPreview(GameTestHelper test, Viewer owner, int length) {
        int result = MineBotCommand.dispatch(owner.player, "command bridge MB-Span " + length);
        test.assertTrue(result == 0 && owner.message.contains("cobblestone"), "Expected stock refusal: " + owner.message);
    }

    private record Course(GameTestHelper test, SessionManager manager, GameTestSequence sequence, Viewer owner,
                          Viewer other, ServerPlayer bot, BlockPos lip) {
        private void setup(int length) {
            bot.snapTo(Vec3.atBottomCenterOf(lip.above()), 0, 0);
            bot.setOnGround(true);
            var inventory = bot.getInventory();
            inventory.clearContent();
            inventory.setSelectedSlot(0);
            inventory.setItem(0, new ItemStack(Items.COBBLESTONE, length));
            owner.player.setYRot(-90);
            for (int i = 1; i <= 5; i++) bot.level().removeBlock(lip.east(i), false);
            command(test, owner, "command bridge MB-Span " + length, 1);
        }

        private void check(int placed, int left) {
            test.assertTrue(bot.onGround() && bot.getY() == lip.getY() + 1, "Fell from " + lip + " to " + bot.position());
            for (int i = 1; i <= 5; i++) {
                var state = bot.level().getBlockState(lip.east(i));
                test.assertTrue(i <= placed ? state.is(Blocks.COBBLESTONE) : state.isAir(), "Unexpected block " + i);
            }
            test.assertValueEqual(bot.getInventory().countItem(Items.COBBLESTONE), left, "Cobblestone left");
        }

        private void abort() {
            var slot = manager.task(ID).orElseThrow();
            sequence.thenExecute(() -> {
                setup(3);
                manager.onDamage(bot);
                command(test, owner, "command confirm MB-Span", 0);
            }).thenExecuteAfter(15, () -> {
                check(0, 3);
                setup(3);
                command(test, owner, "command confirm MB-Span", 1);
                var pos = lip.east(2).above(3);
                test.assertTrue(bot.level().isPositionEntityTicking(pos), "Falling sand chunk is not ticking");
                bot.level().setBlockAndUpdate(pos, Blocks.SAND.defaultBlockState());
                FallingBlockEntity.fall(bot.level(), pos, Blocks.SAND.defaultBlockState());
            }).thenExecuteAfter(30, () -> {
                check(0, 3);
                test.assertTrue(slot.active().isEmpty(), "Building into falling sand");
                setup(3);
                command(test, owner, "command confirm MB-Span", 1);
            }).thenWaitUntil(() -> test.assertTrue(bot.getX() > lip.getX() + 1, "Not at edge " + slot.status()))
                    .thenExecute(() -> command(test, owner, "command stop MB-Span", 1))
                    .thenExecuteAfter(20, () -> {
                        check(0, 3);
                        setup(3);
                        command(test, owner, "command confirm MB-Span", 1);
                    }).thenWaitUntil(() -> test.assertValueEqual(slot.outcome().completed(), 2, slot.status()))
                    .thenExecute(() -> command(test, owner, "command stop MB-Span", 1))
                    .thenExecuteAfter(30, () -> {
                        check(2, 1);
                        command(test, owner, "command resume MB-Span", 0);
                        command(test, owner, "command confirm MB-Span", 0);
                    });
        }

        private void veto(Supplier<InteractionResult> effect) {
            var slot = manager.task(ID).orElseThrow();
            sequence.thenExecute(() -> {
                setup(2);
                callback = effect;
                command(test, owner, "command confirm MB-Span", 1);
            }).thenWaitUntil(() -> test.assertTrue(callback == null, slot.status()))
                    .thenExecuteAfter(1, () -> {
                        other.player.snapTo(Vec3.atBottomCenterOf(lip.above().west(6).north(2)), 0, 0);
                        other.player.setOnGround(true);
                    }).thenExecuteAfter(18, () -> {
                        check(0, 2);
                        test.assertTrue(slot.active().isEmpty(), "Retried a vetoed placement");
                    });
        }

        private void shaft() {
            var cell = lip.east();
            var level = bot.level();
            sequence.thenExecute(() -> {
                level.setBlockAndUpdate(cell.below(3), Blocks.STONE.defaultBlockState());
                for (var p : new BlockPos[]{cell.below(), cell.below(2)}) {
                    for (var side : Direction.Plane.HORIZONTAL)
                        level.setBlockAndUpdate(p.relative(side), Blocks.STONE.defaultBlockState());
                    level.setBlockAndUpdate(p, Blocks.LADDER.defaultBlockState()
                            .setValue(LadderBlock.FACING, Direction.NORTH));
                }
            });
            sequence.thenExecute(() -> {
                var inventory = bot.getInventory();
                bot.snapTo(Vec3.atBottomCenterOf(lip.above()), 0, 0);
                bot.setOnGround(true);
                inventory.clearContent();
                owner.player.setYRot(-90);
                command(test, owner, "command bridge MB-Span 1", 1);
                var slot = manager.task(ID).orElseThrow();
                test.assertTrue(slot.pause().isPresent(), "No supply pause");
                inventory.setItem(0, new ItemStack(Items.COBBLESTONE));
                other.player.snapTo(Vec3.atBottomCenterOf(cell.below(2)), 0, 0);
                command(test, owner, "command resume MB-Span", 0);
                other.player.snapTo(Vec3.atBottomCenterOf(lip.above().west(6).north(2)), 0, 0);
                test.assertTrue(slot.pause().isEmpty() && slot.active().isEmpty(), "Retained a blocked bridge");
                command(test, owner, "command resume MB-Span", 0);
                command(test, owner, "command confirm MB-Span", 0);
                check(0, 1);
            });
            veto(() -> {
                other.player.snapTo(Vec3.atBottomCenterOf(cell.below(2)), 0, 0);
                other.player.setOnGround(true);
                return InteractionResult.PASS;
            });
            sequence.thenExecute(() -> {
                command(test, owner, "command confirm MB-Span", 0);
                command(test, owner, "command resume MB-Span", 0);
                level.setBlockAndUpdate(cell.below(), Blocks.STONE.defaultBlockState());
                level.removeBlock(cell.below(3), false);
                level.setBlockAndUpdate(cell.below(4), Blocks.STONE.defaultBlockState());
                other.player.snapTo(Vec3.atBottomCenterOf(cell.below(3)), 0, 0);
            });
            complete(1);
            sequence.thenExecute(() ->
                    other.player.snapTo(Vec3.atBottomCenterOf(lip.above().west(6).north(2)), 0, 0));
        }

        private void occupiedWhilePaused() {
            var slot = manager.task(ID).orElseThrow();
            sequence.thenExecute(() -> {
                setup(5);
                command(test, owner, "command confirm MB-Span", 1);
            }).thenWaitUntil(() -> test.assertValueEqual(slot.outcome().completed(), 2, slot.status()))
                    .thenExecute(() -> bot.getInventory().setSelectedItem(new ItemStack(Items.COBBLESTONE)))
                    .thenExecuteAfter(8, () -> {
                        check(2, 1);
                        test.assertTrue(slot.pause().isPresent(), "No partial bridge pause");
                        owner.literals.clear();
                        other.literals.clear();
                        other.player.snapTo(Vec3.atBottomCenterOf(lip.east(4).above()), 0, 0);
                        other.player.setOnGround(true);
                        other.player.setDeltaMovement(Vec3.ZERO);
                        manager.tick();
                        other.player.snapTo(Vec3.atBottomCenterOf(lip.above().west(6).north(2)), 0, 0);
                    }).thenExecuteAfter(8, () -> {
                        check(2, 1);
                        test.assertTrue(slot.active().isEmpty() && slot.pause().isEmpty(), "Retained a blocked bridge");
                        test.assertTrue(owner.literals.size() == 1 && owner.message.contains("Placed 2 of 5")
                                && owner.message.contains("occupied"), "Passive bridge notice " + owner.literals);
                        test.assertFalse(other.literals.stream().anyMatch(text -> text.contains("Placed")), "Leaked progress");
                        command(test, owner, "command resume MB-Span", 0);
                        command(test, owner, "command confirm MB-Span", 0);
                    });
        }

        private void pauseAndResume() {
            var slot = manager.task(ID).orElseThrow();
            sequence.thenExecute(() -> {
                setup(5);
                command(test, owner, "command confirm MB-Span", 1);
            }).thenWaitUntil(() -> test.assertValueEqual(slot.outcome().completed(), 2, slot.status()))
                    .thenExecute(() -> bot.getInventory().clearContent())
                    .thenExecuteAfter(12, () -> {
                        check(2, 0);
                        test.assertTrue(slot.pause().isPresent(), "Lost partial work");
                        owner.player.setYRot(90);
                        bot.getInventory().setItem(13, new ItemStack(Items.COBBLESTONE, 3));
                    }).thenExecuteAfter(12, () -> {
                        check(2, 3);
                        command(test, owner, "command resume MB-Span", 1);
                        test.assertTrue(owner.message.contains("3 cobblestone")
                                && owner.message.contains(lip.east(3).toShortString())
                                && owner.message.contains(lip.east(5).toShortString())
                                && owner.message.contains("/minebot command confirm MB-Span"), owner.message);
                    }).thenExecuteAfter(15, () -> {
                        check(2, 3);
                        command(test, owner, "command confirm MB-Span", 1);
                    }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                    .thenExecute(() -> check(5, 0));
        }

        private void loseLastStackAtEdge() {
            var slot = manager.task(ID).orElseThrow();
            sequence.thenExecute(() -> {
                setup(1);
                callback = () -> {
                    bot.getInventory().clearContent();
                    return InteractionResult.PASS;
                };
                command(test, owner, "command confirm MB-Span", 1);
            }).thenWaitUntil(() -> test.assertTrue(callback == null, slot.status()))
                    .thenExecuteAfter(8, () -> {
                        check(0, 0);
                        test.assertTrue(slot.pause().isPresent(), "Lost stack did not pause");
                        bot.getInventory().setItem(9, new ItemStack(Items.COBBLESTONE));
                        command(test, owner, "command resume MB-Span", 1);
                    }).thenExecuteAfter(10, () -> {
                        check(0, 1);
                        command(test, owner, "command confirm MB-Span", 1);
                    }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                    .thenExecute(() -> {
                        test.assertValueEqual(slot.outcome().state(), State.DONE, slot.status());
                        check(1, 0);
                    });
        }

        private void adventure() {
            var slot = manager.task(ID).orElseThrow();
            sequence.thenExecute(() -> {
                bot.setGameMode(GameType.ADVENTURE);
                test.assertValueEqual(bot.gameMode(), GameType.ADVENTURE, "Adventure body");
                setup(1);
                command(test, owner, "command confirm MB-Span", 1);
            }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                    .thenExecute(() -> {
                        check(0, 1);
                        test.assertTrue(slot.outcome().state() == State.BLOCKED
                                && slot.outcome().reason().contains("Adventure"), slot.status());
                    }).thenExecuteAfter(2, () -> {
                        test.assertValueEqual(bot.gameMode(), GameType.ADVENTURE, "Mode after refusal");
                        setup(2);
                        // Only the second support is cobblestone. Spending the flexible stack
                        // first would strand the companion even with enough permitted blocks.
                        bot.getInventory().setItem(0, allowedOn("[\"minecraft:stone\",\"minecraft:cobblestone\"]"));
                        bot.getInventory().setItem(1, new ItemStack(Items.COBBLESTONE));
                        bot.getInventory().setItem(8, allowedOn("\"minecraft:stone\""));
                        command(test, owner, "command confirm MB-Span", 1);
                    }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                    .thenExecuteAfter(4, () -> {
                        test.assertValueEqual(bot.gameMode(), GameType.ADVENTURE, "Mode after placement");
                        var outcome = slot.outcome();
                        bot.setGameMode(GameType.SURVIVAL);
                        test.assertValueEqual(outcome.state(), State.DONE, outcome.reason());
                        check(2, 1);
                        test.assertTrue(bot.getInventory().getItem(1).is(Items.COBBLESTONE)
                                && bot.getInventory().getItem(8).isEmpty(), "Wrong adventure stack consumed");
                    });
        }

        private ItemStack allowedOn(String blocks) {
            var permitted = new ItemStack(Items.COBBLESTONE);
            permitted.set(DataComponents.CAN_PLACE_ON, AdventureModePredicate.CODEC.parse(
                    bot.registryAccess().createSerializationContext(JsonOps.INSTANCE),
                    JsonParser.parseString("[{\"blocks\":" + blocks + "}]")).getOrThrow());
            return permitted;
        }

        private void complete(int length) {
            var slot = manager.task(ID).orElseThrow();
            sequence.thenExecute(() -> {
                if (length == 4) bot.setGameMode(GameType.CREATIVE);
                test.assertValueEqual(bot.gameMode(), length == 4 ? GameType.CREATIVE : GameType.SURVIVAL,
                        "Mode before bridge");
                setup(length);
                if (length == 5) {
                    var inv = bot.getInventory();
                    inv.setItem(0, new ItemStack(Items.COBBLESTONE, 2));
                    inv.setItem(11, new ItemStack(Items.COBBLESTONE, 2));
                    inv.setItem(8, new ItemStack(Items.COBBLESTONE));
                }
                command(test, owner, "command confirm MB-Span", 1);
            }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                    .thenExecuteAfter(4, () -> {
                        test.assertValueEqual(slot.outcome().state(), State.DONE, slot.status());
                        check(length, 0);
                        if (length == 4) {
                            test.assertValueEqual(bot.gameMode(), GameType.CREATIVE, "Mode after placement");
                            bot.setGameMode(GameType.SURVIVAL);
                        }
                    });
        }
    }
}
