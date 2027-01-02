package dev.minebot;

import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.bot.SurvivalRestore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

public final class RestoreTest {
    private static final int SURVIVAL_TICKS = 2400;
    // Membership pins names and bodies to their original owner across the whole GameTest save.
    // Keep these identities for the duration of one test, including manager restarts.
    private final BotId ID = new BotId(UUID.randomUUID());
    private final BotId RIVAL = new BotId(UUID.randomUUID());
    private final BotId BED_ID = new BotId(UUID.randomUUID());
    private boolean nearDeadline;

    static String botName(BotId id) {
        return "MB-" + id.value().toString().replace("-", "").substring(0, 13);
    }

    static String registration(BotId id, Path world, UUID owner, BlockPos camp) {
        var uuid = id.value();
        var body = new UUID((uuid.getMostSignificantBits() & ~0xf000L) | 0x8000L, uuid.getLeastSignificantBits());
        return """
                {"world":"%s","id":"%s","owner":"%s","body":"%s","name":"%s",
                 "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}
                """.formatted(world.getFileName(), uuid, owner, body, botName(id), camp.getX(), camp.getY(), camp.getZ());
    }

    private static Path config(Path world, BotId id) {
        return world.resolve("restore-test-" + id.value() + ".json");
    }

    @FunctionalInterface
    private interface Joined {
        void run(GameTestHelper test, ServerPlayer owner, BlockPos camp, SessionManager manager, SessionFixture fixture);
    }

    @GameTest(environment = "minebot-gametest:restore", maxTicks = SURVIVAL_TICKS)
    public void injuredRejoinKeepsInventory(GameTestHelper test) throws ReflectiveOperationException {
        // Fabric reuses the entrypoint on reruns. Bind the callbacks to one fresh set of IDs.
        var run = new RestoreTest();
        run.start(test, run.ID, "Keeper", run::survival);
    }

    // A distinct environment serializes these managers, each of which owns the world profile lock.
    @GameTest(environment = "minebot-gametest:boundary_bed", maxTicks = 1200)
    public void boundaryBedNeedsLoadedNeighbour(GameTestHelper test) throws ReflectiveOperationException {
        var run = new RestoreTest();
        run.start(test, run.BED_ID, "BedKeeper", run::boundaryBed);
    }

    @GameTest(environment = "minebot-gametest:invalid_logout", maxTicks = 1200)
    public void rejectedLogoutFailsSettlementAndPreventsRejoin(GameTestHelper test) throws ReflectiveOperationException {
        var id = new BotId(UUID.randomUUID());
        start(test, id, "SaveKeeper", (helper, owner, camp, manager, fixture) -> {
            var bot = manager.body(id).orElseThrow();
            var bodyId = bot.getUUID();
            var server = owner.level().getServer();
            var marker = server.getWorldPath(LevelResource.ROOT).resolve("minebot").resolve(bodyId + ".state");
            // Force an invalid game-mode field, bypassing the normal before-write veto.
            // Even a correctly stamped vanilla save cannot legitimize a spectator body.
            try {
                var field = net.minecraft.server.level.ServerPlayerGameMode.class.getDeclaredField("gameModeForPlayer");
                field.setAccessible(true);
                field.set(bot.gameMode, GameType.SPECTATOR);
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
            test.assertTrue(bot.isSpectator(), "Could not simulate a corrupt body");
            manager.leave(owner.getUUID(), id);
            var settlement = pending(manager, id);
            fixture.await("Rejected logout", settlement.handle((ignored, error) -> null));
            var sequence = test.startSequence().thenWaitUntil(() -> test.assertTrue(settlement.isDone(), "Logout"));
            // First admission observes the failed settlement. The next must still find an ACTIVE claim.
            for (int attempt = 0; attempt < 2; attempt++) {
                sequence.thenExecute(() -> manager.join(owner.getUUID(), id))
                        .thenWaitUntil(() -> test.assertTrue(manager.state(id) != SessionManager.State.JOINING,
                                "Waiting for refused admission"))
                        .thenExecute(() -> {
                            test.assertValueEqual(manager.state(id), SessionManager.State.OFFLINE, "Rejoined");
                            test.assertTrue(server.getPlayerList().getPlayer(bodyId) == null, "Leaked body");
                            fixture.await("Rejected admission cleanup", pending(manager, id));
                        });
            }
            sequence.thenExecute(() -> {
                var protectedClaim = pending(manager, id).thenApplyAsync(ignored -> {
                    try {
                        return Files.readString(marker).contains(" ACTIVE ");
                    } catch (IOException ex) {
                        throw new AssertionError(ex);
                    }
                });
                fixture.await("Persistent logout protection", protectedClaim);
                test.startSequence().thenWaitUntil(() -> test.assertTrue(protectedClaim.isDone(), "Reading claim"))
                        .thenExecute(() -> {
                            test.assertTrue(protectedClaim.resultNow(), "Claim released");
                            test.assertTrue(settlement.isCompletedExceptionally(),
                                    "Rejected survival save reported a successful logout");
                            test.succeed();
                        });
            });
        });
    }

    @GameTest(environment = "minebot-gametest:missing_logout", maxTicks = 1200)
    public void missingSaveOnStopFailsSettlementAndReleasesLock(GameTestHelper test) throws ReflectiveOperationException {
        var id = new BotId(UUID.randomUUID());
        start(test, id, "StopKeeper", (helper, owner, camp, manager, fixture) -> {
            var world = owner.level().getServer().getWorldPath(LevelResource.ROOT);
            // Removal callback arrived without a removal save. A later stop must still fail closed.
            SurvivalRestore.onRemoved(manager.body(id).orElseThrow());
            manager.stop();
            var settlement = pending(manager, id);
            var reopened = settlement.handleAsync((ignored, failure) -> {
                try (var next = SessionFixture.prepareSession(config(world, id), world)) {
                    return failure != null;
                } catch (IOException ex) {
                    throw new AssertionError(ex);
                }
            });
            fixture.await("Reopening after missing save", reopened);
            test.startSequence().thenWaitUntil(() -> test.assertTrue(reopened.isDone(), "Profile lock"))
                    .thenExecute(() -> {
                        test.assertTrue(reopened.resultNow(), "Missing save reported success on stop");
                        test.succeed();
                    });
        });
    }

    private static Object field(Object instance, String name) {
        try {
            var field = instance.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(instance);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError(ex);
        }
    }

    private static CompletableFuture<?> pending(SessionManager manager, BotId id) {
        return (CompletableFuture<?>) ((Map<?, ?>) field(manager, "pending")).get(id);
    }

    // Freezing GameTest time still runs Fabric's server tick, spending the anchor retry budget.
    // Only these independent disk workers can finish without the server. Never wait here for
    // player removal, chunk loading, placement or a callback scheduled on the server.
    private void awaitRestoreIO(GameTestHelper test, SessionManager manager, BotId id) {
        awaitWorker(test, "Logout verification", pending(manager, id));
        if (manager.state(id) != SessionManager.State.JOINING) return;
        var session = ((Map<?, ?>) field(manager, "sessions")).get(id);
        var attempt = field(session, "attempt");
        // CarpetBody holds the claim and anchor-intent futures, separate from its placement result.
        awaitWorker(test, "Restore admission", (CompletableFuture<?>) field(attempt, "admission"));
        var receipt = (CompletableFuture<?>) field(attempt, "receipt");
        awaitWorker(test, "Anchor receipt", receipt);
        if (!nearDeadline && receipt != null && !(boolean) field(attempt, "charged")) {
            // The real INTENT just completed. Model a slow worker with one tick left before timeout.
            try {
                var waits = attempt.getClass().getDeclaredField("ticks");
                waits.setAccessible(true);
                waits.setInt(attempt, 99);
                nearDeadline = true;
            } catch (ReflectiveOperationException failure) {
                throw new AssertionError(failure);
            }
        }
    }

    private static void awaitWorker(GameTestHelper test, String phase, CompletableFuture<?> work) {
        if (work == null || work.isDone()) return;
        long tick = test.getTick();
        long start = System.nanoTime();
        try {
            work.get(1, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            test.fail(phase + " interrupted at tick " + tick);
        } catch (ExecutionException | TimeoutException failure) {
            test.fail(phase + " failed at tick " + tick + ": " + failure);
        } finally {
            LoggerFactory.getLogger(RestoreTest.class).info("{} observed at tick {} waited {} ms ({})",
                    phase, tick, (System.nanoTime() - start) / 1_000_000, work.state());
        }
    }

    private static String progress(SessionManager manager, ServerPlayer owner, BotId id) {
        var settlement = pending(manager, id);
        return " [" + manager.state(id) + ", " + manager.inactiveReason(owner.getUUID(), id).orElse("no recovery")
                + ", save=" + (settlement == null ? "none" : settlement.state())
                + ", body=" + manager.body(id).map(body -> body.level().dimension().identifier()
                        + " " + body.position()).orElse("absent") + "]";
    }

    static OverheadTest.Viewer authenticatedViewer(GameTestHelper test, BlockPos at, String name)
            throws ReflectiveOperationException {
        var server = test.getLevel().getServer();
        boolean authenticated = server.usesAuthentication();
        boolean whitelisted = server.isUsingWhitelist();
        boolean enforced = server.isEnforceWhitelist();
        Runnable restore = () -> {
            server.setEnforceWhitelist(enforced);
            server.setUsingWhitelist(whitelisted);
            server.setUsesAuthentication(authenticated);
        };
        try {
            server.setUsesAuthentication(true);
            server.setUsingWhitelist(true);
            server.setEnforceWhitelist(true);
            var viewer = new OverheadTest.Viewer(test, at, name);
            viewer.fixture.defer(restore);
            return viewer;
        } catch (ReflectiveOperationException | RuntimeException | Error failure) {
            restore.run();
            throw failure;
        }
    }

    private void start(GameTestHelper test, BotId id, String ownerName, Joined joined) throws ReflectiveOperationException {
        var level = test.getLevel();
        var server = level.getServer();
        test.assertTrue(server instanceof GameTestServer, "Requires an isolated GameTest server");
        var camp = test.absolutePos(new BlockPos(2, 1, 2));
        for (int x = 1; x <= 3; x++) test.setBlock(x, 0, 2, Blocks.STONE);
        test.setBlock(2, 0, 1, Blocks.STONE);
        // Automatic revival requires a live human owner connection, just like command dispatch.
        var viewer = authenticatedViewer(test, camp.west(), ownerName);
        var owner = viewer.player;
        var fixture = viewer.fixture;
        var ownerId = owner.getUUID();
        var world = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        // Follow both actors across manager restarts. Negative logout tests handle expected failures separately.
        if (id.equals(ID)) test.onEachTick(() -> MineBot.sessions(server).ifPresent(active -> {
            awaitRestoreIO(test, active, ID);
            awaitRestoreIO(test, active, RIVAL);
        }));
        if (id.equals(BED_ID)) test.onEachTick(() -> MineBot.sessions(server).ifPresent(active ->
                awaitRestoreIO(test, active, BED_ID)));
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var rows = registration(id, world, ownerId, camp);
                if (id.equals(ID)) rows += "," + registration(RIVAL, world, ownerId, camp.north());
                var config = Files.writeString(config(world, id), "{\"bots\":[" + rows + "]}");
                return SessionFixture.prepareSession(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        fixture.whenActive(test, loaded, manager -> {
            manager.join(owner.getUUID(), id);
            test.startSequence().thenWaitUntil(() -> test.assertTrue(
                    manager.state(id) != SessionManager.State.JOINING, "Joining"))
                    .thenExecute(() -> {
                        test.assertValueEqual(manager.state(id), SessionManager.State.ONLINE, "First join");
                        joined.run(test, owner, camp, manager, fixture);
                    });
        });
    }

    private void survival(GameTestHelper test, ServerPlayer owner, BlockPos camp, SessionManager manager,
                          SessionFixture fixture) {
        var level = owner.level();
        var rules = level.getGameRules();
        boolean original = rules.get(GameRules.KEEP_INVENTORY);
        fixture.defer(() -> rules.set(GameRules.KEEP_INVENTORY, original, level.getServer()));
        var away = Vec3.atBottomCenterOf(camp.east());
        var sequence = test.startSequence();
        var injured = manager.body(ID).orElseThrow();
        for (var mode : GameType.values()) {
            owner.setGameMode(mode);
            for (var allowed : List.of(GameType.SURVIVAL, GameType.CREATIVE, GameType.ADVENTURE)) {
                injured.setGameMode(allowed);
                test.assertValueEqual(injured.gameMode(), allowed, "Companion mode");
                test.assertFalse(injured.setGameMode(GameType.SPECTATOR), "Companion entered spectator");
                test.assertValueEqual(injured.gameMode(), allowed, "Spectator attempt changed mode");
                test.assertTrue(manager.body(ID).orElseThrow() == injured, "Mode change removed companion");
                boolean accepted = false;
                try {
                    manager.runner().issueTogether(owner.getUUID(), List.of(ID), "follow");
                    accepted = true;
                } catch (IllegalArgumentException denied) {
                    test.assertTrue(denied.getMessage().contains("survival"), "Unexpected refusal " + denied);
                }
                test.assertTrue(accepted == (mode == GameType.SURVIVAL), "Follow authority " + mode + "/" + allowed);
                manager.stop(owner.getUUID(), ID);
            }
        }
        owner.setGameMode(GameType.SURVIVAL);
        injured.setGameMode(GameType.ADVENTURE);
        injured.snapTo(away, 0, 0);
        injured.setHealth(7);
        injured.getFoodData().setFoodLevel(9);
        var pick = new ItemStack(Items.IRON_PICKAXE);
        pick.setDamageValue(47);
        injured.getInventory().setItem(0, pick);
        manager.leave(owner.getUUID(), ID);
        manager.join(owner.getUUID(), ID);
        sequence.thenWaitUntil(() -> test.assertValueEqual(manager.state(ID), SessionManager.State.ONLINE, "Injured rejoin"))
                .thenExecute(() -> {
                    var bot = manager.body(ID).orElseThrow();
                    test.assertValueEqual(bot.gameMode(), GameType.ADVENTURE, "Adventure rejoin");
                    test.assertValueEqual(bot.getHealth(), 7F, "Health");
                    test.assertValueEqual(bot.getFoodData().getFoodLevel(), 9, "Food");
                    test.assertValueEqual(bot.position(), away, "Saved position");
                    test.assertValueEqual(bot.getInventory().countItem(Items.IRON_PICKAXE), 1, "Pickaxes");
                    test.assertValueEqual(bot.getInventory().getItem(0).getDamageValue(), 47, "Damage");
                });
        for (boolean keep : new boolean[]{true, false}) {
            BlockPos respawn = keep ? camp.north() : camp;
            var check = new PickaxeCheck(test, camp, keep);
            fixture.defer(() -> {
                if (check.drop != null) check.drop.discard();
            });
            sequence.thenExecute(() -> {
                rules.set(GameRules.KEEP_INVENTORY, keep, level.getServer());
                var bot = manager.body(ID).orElseThrow();
                bot.setGameMode(keep ? GameType.CREATIVE : GameType.ADVENTURE);
                test.assertTrue(check.drops().isEmpty(), "Unexpected pickaxe before death");
                bot.setRespawnPosition(new ServerPlayer.RespawnConfig(
                        LevelData.RespawnData.of(level.dimension(), camp.east(), 0, 0), true), false);
                owner.setRespawnPosition(new ServerPlayer.RespawnConfig(
                        LevelData.RespawnData.of(level.dimension(), respawn, 0, 0), true), false);
                bot.giveExperiencePoints(42 - bot.totalExperience);
                test.assertTrue(bot.connection.hasClientLoaded(), "Fake client did not finish loading");
                test.assertTrue(bot.hurtServer(level, level.damageSources().genericKill(), Float.MAX_VALUE),
                        "Lethal damage was rejected");
                test.assertTrue(manager.body(ID).isEmpty() && manager.task(ID).isEmpty(),
                        "Carpet restored health before removal, exposing the dead session");
                check.onDeath();
                check.assertInventory(bot);
                // A later rule change cannot alter this death's inventory or experience settlement.
                rules.set(GameRules.KEEP_INVENTORY, !keep, level.getServer());
                ServerLivingEntityEvents.AFTER_DEATH.invoker().afterDeath(bot, level.damageSources().genericKill());
                manager.stop(owner.getUUID(), ID);
            }).thenWaitUntil(() -> test.assertTrue(manager.body(ID).filter(p -> p.blockPosition().equals(respawn))
                    .isPresent(), "Automatic respawn at owner point" + progress(manager, owner, ID)))
                    .thenExecute(() -> {
                        var bot = manager.body(ID).orElseThrow();
                        test.assertValueEqual(owner.getRespawnConfig().respawnData().pos(), respawn, "Owner point");
                        test.assertValueEqual(bot.totalExperience, keep ? 42 : 0, "Death experience");
                        test.assertValueEqual(bot.getHealth(), bot.getMaxHealth(), "Respawn health");
                        test.assertValueEqual(bot.getFoodData().getFoodLevel(), 20, "Respawn food");
                        test.assertValueEqual(bot.gameMode(), keep ? GameType.CREATIVE : GameType.ADVENTURE,
                                "Respawn changed companion mode");
                        check.assertInventory(bot);
                        bot.setGameMode(GameType.SURVIVAL);
                    });
        }
        var server = level.getServer();
        var originalSpawn = server.getRespawnData();
        int originalRadius = rules.get(GameRules.RESPAWN_RADIUS);
        // Vanilla selects the top surface. Build our own temporary floor above any elevated
        // course from an earlier batch in this column before checking the exact spawn point.
        var column = camp.east();
        int surface = level.getHeight(Heightmap.Types.WORLD_SURFACE, column.getX(), column.getZ());
        var worldPoint = column.above(Math.max(48, surface + 1 - column.getY()));
        sequence.thenExecute(() -> {
            // A temporarily occupied world spawn must not overlap the owner.
            var originalFloor = level.getBlockState(worldPoint.below());
            fixture.defer(() -> {
                server.setRespawnData(originalSpawn);
                rules.set(GameRules.RESPAWN_RADIUS, originalRadius, server);
                level.setBlockAndUpdate(worldPoint.below(), originalFloor);
            });
            level.setBlockAndUpdate(worldPoint.below(), Blocks.STONE.defaultBlockState());
            server.setRespawnData(LevelData.RespawnData.of(level.dimension(), worldPoint, 0, 0));
            rules.set(GameRules.RESPAWN_RADIUS, 0, server);
            owner.snapTo(Vec3.atBottomCenterOf(worldPoint), 0, 0);
            var bot = manager.body(ID).orElseThrow();
            owner.setRespawnPosition(null, false);
            test.assertTrue(bot.hurtServer(level, level.damageSources().genericKill(), Float.MAX_VALUE),
                    "Death without a personal spawn");
        }).thenExecuteAfter(25, () -> {
                    test.assertTrue(manager.body(ID).isEmpty(), "Obstructed world spawn");
                    owner.snapTo(Vec3.atBottomCenterOf(camp.west()), 0, 0);
                }).thenWaitUntil(() -> test.assertValueEqual(manager.state(ID), SessionManager.State.ONLINE,
                        "No bed" + progress(manager, owner, ID)))
                .thenExecute(() -> {
                    test.assertValueEqual(manager.body(ID).orElseThrow().blockPosition(), worldPoint, "World spawn");
                    anchor(test, owner, manager, fixture, worldPoint);
                });
    }

    private void anchor(GameTestHelper test, ServerPlayer owner, SessionManager manager,
                        SessionFixture fixture, BlockPos worldPoint) {
        var nether = owner.level().getServer().getLevel(Level.NETHER);
        test.assertTrue(nether != null, "Nether dimension missing");
        var point = new BlockPos(8, 100, 8);
        var chunk = new ChunkPos(0, 0);
        var chunks = nether.getChunkSource();
        var ticket = new TicketType(TicketType.NO_TIMEOUT, TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION);
        fixture.defer(() -> chunks.removeTicketWithRadius(ticket, chunk, 2));
        fixture.await("Nether course", chunks.addTicketAndLoadWithRadius(ticket, chunk, 2));
        var sequence = test.startSequence().thenWaitUntil(() ->
                test.assertTrue(nether.areEntitiesActuallyLoadedAndTicking(chunk), "Nether course loaded"));
        sequence.thenExecute(() -> {
            for (var pos : BlockPos.betweenClosed(point.offset(-2, -1, -2), point.offset(2, 3, 2)))
                nether.setBlock(pos, (pos.getY() < point.getY() ? Blocks.STONE : Blocks.AIR).defaultBlockState(),
                        Block.UPDATE_KNOWN_SHAPE);
            nether.setBlockAndUpdate(point, Blocks.RESPAWN_ANCHOR.defaultBlockState()
                    .setValue(RespawnAnchorBlock.CHARGE, 2));
            owner.setRespawnPosition(new ServerPlayer.RespawnConfig(
                    LevelData.RespawnData.of(nether.dimension(), point, 0, 0), false), false);
        });
        for (int charge : new int[]{1, 0}) {
            sequence.thenExecute(() -> {
                var bot = manager.body(ID).orElseThrow();
                test.assertTrue(bot.hurtServer(bot.level(), bot.level().damageSources().genericKill(), Float.MAX_VALUE),
                        "Nether test death");
                ServerLivingEntityEvents.AFTER_DEATH.invoker().afterDeath(bot, bot.level().damageSources().genericKill());
            });
            if (charge == 1) {
                // Occupy every landing after the debit. The paid candidate must wait without charging again.
                sequence.thenWaitUntil(() -> test.assertValueEqual(nether.getBlockState(point)
                                .getValue(RespawnAnchorBlock.CHARGE), 1, "Waiting for debit"))
                        .thenExecute(() -> {
                            test.assertTrue(nearDeadline, "Did not exercise the last pre-debit tick");
                            test.assertValueEqual(manager.state(ID), SessionManager.State.JOINING,
                                    "Payment inherited the pre-debit timeout");
                            test.assertTrue(manager.body(ID).isEmpty(), "Controllable before payment confirmation");
                            for (var pos : BlockPos.betweenClosed(point.offset(-2, 0, -2), point.offset(2, 3, 2)))
                                if (!pos.equals(point)) nether.setBlock(pos, Blocks.STONE.defaultBlockState(),
                                        Block.UPDATE_KNOWN_SHAPE);
                        }).thenExecuteAfter(110, () -> {
                            test.assertValueEqual(manager.state(ID), SessionManager.State.JOINING,
                                    "Occupied paid landing released or placed early");
                            test.assertTrue(manager.body(ID).isEmpty(), "Placed inside a solid block");
                            test.assertValueEqual(nether.getBlockState(point).getValue(RespawnAnchorBlock.CHARGE), 1,
                                    "Charged again during wait");
                            for (var pos : BlockPos.betweenClosed(point.offset(-2, 0, -2), point.offset(2, 3, 2)))
                                if (!pos.equals(point)) nether.setBlock(pos, Blocks.AIR.defaultBlockState(),
                                        Block.UPDATE_KNOWN_SHAPE);
                        });
            }
            sequence.thenWaitUntil(() -> test.assertTrue(manager.body(ID).filter(b -> b.level() == nether
                    && nether.getBlockState(point).getValue(RespawnAnchorBlock.CHARGE) == charge).isPresent(),
                    "One anchor charge per respawn" + progress(manager, owner, ID)))
                    .thenExecute(() -> manager.leave(owner.getUUID(), ID))
                    .thenExecute(() -> manager.join(owner.getUUID(), ID))
                    .thenWaitUntil(() -> test.assertTrue(manager.body(ID).filter(b -> b.level() == nether)
                            .isPresent(), "Rejoin in saved Nether dimension" + progress(manager, owner, ID)))
                    .thenExecute(() -> test.assertValueEqual(nether.getBlockState(point)
                            .getValue(RespawnAnchorBlock.CHARGE), charge, "No charge on rejoin"));
        }
        sequence.thenExecute(() -> {
            var bot = manager.body(ID).orElseThrow();
            test.assertTrue(bot.hurtServer(nether, nether.damageSources().genericKill(), Float.MAX_VALUE),
                    "Death with empty anchor");
        }).thenWaitUntil(() -> test.assertTrue(manager.body(ID).filter(b -> b.level() == owner.level()
                        && b.blockPosition().equals(worldPoint)).isPresent(),
                        "Empty anchor fallback" + progress(manager, owner, ID)))
                .thenExecute(() -> {
                    test.assertValueEqual(owner.getRespawnConfig().respawnData().pos(), point,
                            "Fallback must preserve owner anchor");
                    lastCharge(test, owner, manager, fixture, point, worldPoint);
                });
    }

    private void lastCharge(GameTestHelper test, ServerPlayer owner, SessionManager manager,
                            SessionFixture fixture, BlockPos point, BlockPos worldPoint) {
        var nether = owner.level().getServer().getLevel(Level.NETHER);
        var limit = manager.changeLimit(owner.getUUID(), 2).toCompletableFuture();
        fixture.await("Second registration", limit);
        var first = manager.body(ID).orElseThrow();
        test.startSequence().thenWaitUntil(() -> test.assertTrue(limit.isDone(), "Two usable registrations"))
                .thenExecute(() -> manager.join(owner.getUUID(), RIVAL))
                .thenWaitUntil(() -> test.assertTrue(manager.body(RIVAL).isPresent(), "Second companion present"))
                .thenExecute(() -> {
                    var second = manager.body(RIVAL).orElseThrow();
                    nether.setBlockAndUpdate(point, Blocks.RESPAWN_ANCHOR.defaultBlockState()
                            .setValue(RespawnAnchorBlock.CHARGE, 1));
                    for (var bot : List.of(first, second))
                        test.assertTrue(bot.hurtServer(owner.level(), owner.level().damageSources().genericKill(),
                                Float.MAX_VALUE), "Same-tick death");
                })
                .thenWaitUntil(() -> test.assertTrue(manager.body(ID).filter(b -> b.level() == nether).isPresent()
                        && manager.body(RIVAL).filter(b -> b.level() == owner.level()
                        && b.blockPosition().equals(worldPoint)).isPresent(), "Last charge and fallback"
                                + progress(manager, owner, ID) + progress(manager, owner, RIVAL)))
                .thenExecute(() -> {
                    test.assertValueEqual(nether.getBlockState(point).getValue(RespawnAnchorBlock.CHARGE), 0,
                            "Exactly one charge used");
                    var ownerId = owner.getUUID();
                    test.assertValueEqual(manager.registry().roster(ownerId), List.of(ID, RIVAL), "Registration order");
                    nether.setBlockAndUpdate(point, Blocks.RESPAWN_ANCHOR.defaultBlockState()
                            .setValue(RespawnAnchorBlock.CHARGE, 1));
                    // Reverse registration order and stop the first victim before either logout can settle.
                    var victims = List.of(manager.body(RIVAL).orElseThrow(), manager.body(ID).orElseThrow());
                    for (var bot : victims)
                        test.assertTrue(bot.hurtServer(bot.level(), bot.level().damageSources().genericKill(),
                                Float.MAX_VALUE), "Death before ordered restart");
                    manager.stop(ownerId, RIVAL);
                    fixture.whenActive(test, reopen(owner), next -> test.startSequence()
                            .thenWaitUntil(() -> test.assertTrue(next.body(RIVAL).isPresent() && next.body(ID).isPresent(),
                                    "Both must auto-return" + progress(next, owner, RIVAL) + progress(next, owner, ID)))
                            .thenExecute(() -> {
                                var winner = next.body(RIVAL).orElseThrow();
                                var fallback = next.body(ID).orElseThrow();
                                test.assertTrue(winner.level() == nether, "Registration order overrode death order");
                                test.assertTrue(fallback.level() == owner.level() && fallback.blockPosition().equals(worldPoint),
                                        "Second death must use world spawn");
                                test.assertValueEqual(nether.getBlockState(point).getValue(RespawnAnchorBlock.CHARGE),
                                        0, "Last charge used once after restart");
                                test.assertTrue(winner != victims.getFirst() && fallback != victims.getLast(),
                                        "Old body reused");
                                for (var old : victims) {
                                    var players = nether.getServer().getPlayerList().getPlayers();
                                    test.assertValueEqual(players.stream().filter(p -> p.getUUID().equals(old.getUUID()))
                                            .count(), 1L, "One replacement per victim");
                                }
                                test.assertTrue(winner.hurtServer(nether, nether.damageSources().genericKill(),
                                        Float.MAX_VALUE), "Death before freeze");
                                next.changeLimit(ownerId, 1);
                                restart(test, owner, next, fixture, true);
                            }));
                });
    }

    private CompletableFuture<SessionManager.Prepared> reopen(ServerPlayer owner) {
        var server = owner.level().getServer();
        var world = server.getWorldPath(LevelResource.ROOT);
        // The queued Carpet removal can still be pending as shutdown begins.
        return MineBot.deactivate(server).thenApplyAsync(ignored -> {
            try {
                return SessionFixture.prepareSession(config(world, ID), world);
            } catch (IOException failure) {
                throw new AssertionError(failure);
            }
        });
    }

    /** Reopen the same isolated world data and profile lock. Cancel one death, recover the next. */
    private void restart(GameTestHelper test, ServerPlayer owner, SessionManager manager, SessionFixture fixture,
                         boolean cancel) {
        var level = owner.level();
        var server = level.getServer();
        var previous = manager.body(ID).orElseThrow();
        test.assertTrue(previous.hurtServer(previous.level(), previous.level().damageSources().genericKill(), Float.MAX_VALUE),
                "Death before restart");
        if (cancel) manager.leave(owner.getUUID(), ID);
        fixture.whenActive(test, reopen(owner), next -> {
            var sequence = test.startSequence();
            if (cancel) {
                test.assertTrue(next.registry().frozen(owner.getUUID(), RIVAL), "Freeze persisted");
                fixture.await("Thaw rival", next.changeLimit(owner.getUUID(), 2).toCompletableFuture());
                sequence.thenExecuteAfter(30, () -> {
                    test.assertValueEqual(next.state(RIVAL), SessionManager.State.OFFLINE, "Thaw must not auto-join");
                    test.assertValueEqual(next.inactiveReason(owner.getUUID(), RIVAL).orElse(""), "offline after death",
                            "Freeze cancelled automatic recovery");
                    test.assertValueEqual(next.state(ID), SessionManager.State.OFFLINE, "Explicit leave persisted");
                    var point = owner.getRespawnConfig().respawnData().pos();
                    var nether = server.getLevel(Level.NETHER);
                    nether.setBlockAndUpdate(point, Blocks.RESPAWN_ANCHOR.defaultBlockState()
                            .setValue(RespawnAnchorBlock.CHARGE, 1));
                    var ownerId = owner.getUUID();
                    next.queueJoin(ownerId, RIVAL);
                    next.queueJoin(ownerId, ID);
                    next.stop(ownerId, ID);
                    test.assertValueEqual(next.inactiveReason(ownerId, ID).orElse(""), "offline after death",
                            "Stop retained the queued manual recovery");
                    test.assertTrue(next.inactiveReason(ownerId, RIVAL).orElse("").contains("respawning"),
                            "Stopping one queued summon affected a different companion");
                    next.join(ownerId, ID);
                    next.cancelAdmissions(ownerId);
                    for (var id : List.of(ID, RIVAL))
                        test.assertValueEqual(next.inactiveReason(ownerId, id).orElse(""), "offline after death",
                                "Stop all retained a queued manual recovery");
                    // RIVAL died first. Request both manual recoveries in the opposite order.
                    next.queueJoin(owner.getUUID(), ID);
                    next.queueJoin(owner.getUUID(), RIVAL);
                }).thenExecuteAfter(1, () -> test.assertFalse(next.state(ID) == SessionManager.State.JOINING
                                && next.state(RIVAL) == SessionManager.State.JOINING,
                        "Manual recoveries competed for the last charge"));
            }
            sequence.thenWaitUntil(() -> test.assertTrue(next.body(ID).isPresent(),
                            "Recovery after restart" + progress(next, owner, ID)))
                    .thenExecute(() -> {
                        var body = next.body(ID).orElseThrow();
                        test.assertTrue(body != previous && body.getUUID().equals(previous.getUUID()), "Stable identity");
                        test.assertValueEqual(server.getPlayerList().getPlayers().stream()
                                .filter(player -> player.getUUID().equals(body.getUUID())).count(), 1L, "Single body");
                        if (cancel) {
                            test.assertTrue(next.body(RIVAL).filter(bot -> bot.level() == server.getLevel(Level.NETHER))
                                    .isPresent() && body.level() == level, "Manual joins bypassed death order");
                            next.leave(owner.getUUID(), RIVAL);
                            restart(test, owner, next, fixture, false);
                        } else {
                            test.assertTrue(body.hurtServer(level, level.damageSources().genericKill(), Float.MAX_VALUE),
                                    "Death before disconnect");
                            next.leave(owner.getUUID(), ID);
                            test.startSequence().thenWaitUntil(() -> test.assertValueEqual(next.state(ID),
                                            SessionManager.State.OFFLINE, "Waiting for manual recovery"))
                                    .thenExecute(() -> {
                                        next.queueJoin(owner.getUUID(), ID);
                                        owner.connection.onDisconnect(new net.minecraft.network.DisconnectionDetails(
                                                net.minecraft.network.chat.Component.literal("Test disconnect")));
                                        test.assertValueEqual(next.inactiveReason(owner.getUUID(), ID).orElse(""),
                                                "offline after death", "Disconnect retained a queued manual recovery");
                                    }).thenSucceed();
                        }
                    });
        });
    }

    private static final class PickaxeCheck {
        private final GameTestHelper test;
        private final AABB area;
        private final boolean keep;
        private ItemEntity drop;

        PickaxeCheck(GameTestHelper test, BlockPos camp, boolean keep) {
            this.test = test;
            area = new AABB(camp).inflate(5);
            this.keep = keep;
        }

        List<ItemEntity> drops() {
            return test.getLevel().getEntitiesOfClass(ItemEntity.class, area, e -> e.getItem().is(Items.IRON_PICKAXE));
        }

        void onDeath() {
            // The adjacent respawn point is in pickup range. Isolate restored XP from fresh pickups.
            var orbs = test.getLevel().getEntitiesOfClass(ExperienceOrb.class, area, e -> true);
            test.assertValueEqual(orbs.isEmpty(), keep, "Death XP drops");
            orbs.forEach(ExperienceOrb::discard);
            if (!keep) {
                var fresh = drops();
                test.assertValueEqual(fresh.size(), 1, "Fresh drop");
                drop = fresh.getFirst();
                // Keep this one real drop on its block and out of both players' inventories.
                drop.setDeltaMovement(Vec3.ZERO);
                drop.setPickUpDelay(SURVIVAL_TICKS);
            }
        }

        void assertInventory(ServerPlayer bot) {
            int carried = bot.getInventory().countItem(Items.IRON_PICKAXE);
            test.assertValueEqual(carried, keep ? 1 : 0, "Kept pickaxes");
            if (keep) {
                var pick = bot.getInventory().getItem(0);
                test.assertTrue(pick.is(Items.IRON_PICKAXE), "Kept pickaxe slot");
                test.assertValueEqual(pick.getDamageValue(), 47, "Kept damage");
            }
            test.assertValueEqual(carried + assertDrops(), 1, "Total pickaxes after death");
        }

        int assertDrops() {
            var current = drops();
            test.assertValueEqual(current.size(), keep ? 0 : 1, "Dropped pickaxes");
            if (!keep) {
                test.assertTrue(current.getFirst() == drop, "Original death drop");
                test.assertValueEqual(drop.getItem().getCount(), 1, "Dropped stack");
                test.assertValueEqual(drop.getItem().getDamageValue(), 47, "Dropped damage");
            }
            return current.stream().mapToInt(entity -> entity.getItem().getCount()).sum();
        }
    }

    private void boundaryBed(GameTestHelper test, ServerPlayer owner, BlockPos camp, SessionManager manager,
                             SessionFixture fixture) {
        var chunks = owner.level().getChunkSource();
        // A player's view is still expanding after login. Pin one full chunk outside that moving edge.
        int offset = owner.level().getServer().getPlayerList().getViewDistance() + 8;
        int x = (camp.getX() >> 4) + (camp.getX() > 0 ? -offset : offset);
        int z = camp.getZ() >> 4;
        var bedChunk = new ChunkPos(x, z);
        fixture.loadChunk(bedChunk);
        test.startSequence().thenWaitUntil(() -> test.assertTrue(chunks.getChunkNow(x, z) != null, "Bed chunk"))
                .thenExecute(() -> checkBed(test, owner, manager, fixture, x, z));
    }

    private void checkBed(GameTestHelper test, ServerPlayer owner, SessionManager manager, SessionFixture fixture,
                          int x, int z) {
        var level = owner.level();
        var chunks = level.getChunkSource();
        var edge = chunks.getChunkNow(x, z);
        int east = x + 1;
        BlockPos head = new BlockPos((x << 4) + 15, 120, (z << 4) + 8);
        var bed = GameTestApi.redBed().defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.NORTH);
        // Write both bed halves only in the isolated fixture chunk, without notifying neighbours.
        for (var pos : new BlockPos[]{head, head.south()}) {
            edge.setBlockState(pos.below(), Blocks.STONE.defaultBlockState(), Block.UPDATE_KNOWN_SHAPE);
            edge.setBlockState(pos, bed.setValue(BlockStateProperties.BED_PART,
                    pos.equals(head) ? BedPart.HEAD : BedPart.FOOT), Block.UPDATE_KNOWN_SHAPE);
        }
        var bot = manager.body(BED_ID).orElseThrow();
        owner.setRespawnPosition(new ServerPlayer.RespawnConfig(
                LevelData.RespawnData.of(level.dimension(), head, 0, 0), false), false);
        test.assertTrue(bot.connection.hasClientLoaded(), "Bed client did not finish loading");
        test.assertTrue(bot.hurtServer(level, level.damageSources().genericKill(), Float.MAX_VALUE),
                "Bed lethal damage was rejected");
        test.assertTrue(chunks.getChunkNow(east, z) == null, "Fixture must straddle the loaded edge");
        edge.setBlockState(head.west().below(), Blocks.STONE.defaultBlockState(), Block.UPDATE_KNOWN_SHAPE);
        test.startSequence().thenWaitUntil(() -> test.assertTrue(manager.body(BED_ID).filter(p -> p != bot)
                        .isPresent(), "Automatic bed retry" + progress(manager, owner, BED_ID)))
                .thenExecute(() -> {
                    test.assertValueEqual(manager.body(BED_ID).orElseThrow().blockPosition(), head.west(), "Bedside");
                    obstructBed(test, owner, manager, head, fixture);
                });
    }

    private void obstructBed(GameTestHelper test, ServerPlayer owner, SessionManager manager, BlockPos head,
                             SessionFixture fixture) {
        var level = owner.level();
        var server = level.getServer();
        var rules = level.getGameRules();
        var previous = server.getRespawnData();
        int radius = rules.get(GameRules.RESPAWN_RADIUS);
        var fallback = head.west(7).above(10);
        fixture.defer(() -> {
            server.setRespawnData(previous);
            rules.set(GameRules.RESPAWN_RADIUS, radius, server);
        });
        level.setBlockAndUpdate(fallback.below(), Blocks.STONE.defaultBlockState());
        server.setRespawnData(LevelData.RespawnData.of(level.dimension(), fallback, 0, 0));
        rules.set(GameRules.RESPAWN_RADIUS, 0, server);
        var victim = manager.body(BED_ID).orElseThrow();
        test.assertTrue(victim.hurtServer(level, level.damageSources().genericKill(), Float.MAX_VALUE), "Bed death");
        for (var pos : BlockPos.betweenClosed(head.offset(-2, 0, -2), head.offset(2, 2, 3)))
            if (!pos.equals(head) && !pos.equals(head.south()))
                level.setBlock(pos, Blocks.STONE.defaultBlockState(), Block.UPDATE_KNOWN_SHAPE);
        test.startSequence().thenWaitUntil(() -> test.assertTrue(manager.inactiveReason(owner.getUUID(), BED_ID)
                        .orElse("").contains("bed"), "Waiting at blocked bed" + progress(manager, owner, BED_ID)))
                .thenExecuteAfter(25, () -> {
                    test.assertTrue(manager.body(BED_ID).isEmpty(), "Blocked bed bypassed");
                    for (int y = 0; y <= 2; y++)
                        level.setBlock(head.west().above(y), Blocks.AIR.defaultBlockState(), Block.UPDATE_KNOWN_SHAPE);
                }).thenExecuteAfter(2, () -> {
                    var revived = manager.body(BED_ID).orElseThrow();
                    test.assertTrue(revived != victim && revived.blockPosition().equals(head.west()), "Bed wakeup");
                    test.assertTrue(revived.hurtServer(level, level.damageSources().genericKill(), Float.MAX_VALUE),
                            "Final bed death");
                    level.setBlockAndUpdate(head, Blocks.AIR.defaultBlockState());
                }).thenWaitUntil(() -> test.assertTrue(manager.body(BED_ID)
                        .filter(bot -> bot.blockPosition().equals(fallback)).isPresent(),
                        "Destroyed bed fallback" + progress(manager, owner, BED_ID))).thenSucceed();
    }
}
