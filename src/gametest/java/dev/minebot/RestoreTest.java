package dev.minebot;

import carpet.patches.FakeClientConnection;
import com.mojang.authlib.GameProfile;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import java.io.IOException;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class RestoreTest {
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000099"));

    @GameTest(environment = "minebot-gametest:restore", maxTicks = 1200)
    public void injuredRejoinKeepsInventory(GameTestHelper test) {
        var level = test.getLevel();
        var server = level.getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        var camp = test.absolutePos(new BlockPos(2, 1, 2));
        for (int x = 1; x <= 3; x++) test.setBlock(x, 0, 2, Blocks.STONE);
        test.setBlock(2, 0, 1, Blocks.STONE);
        var profile = new GameProfile(UUID.randomUUID(), "Keeper");
        var owner = new ServerPlayer(server, level, profile, ClientInformation.createDefault());
        owner.snapTo(Vec3.atBottomCenterOf(camp.west()), 0, 0);
        server.getPlayerList().placeNewPlayer(new FakeClientConnection(PacketFlow.SERVERBOUND), owner,
                CommonListenerCookie.createInitial(profile, false));
        owner.setGameMode(GameType.SURVIVAL);
        var world = server.getWorldPath(LevelResource.ROOT);
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var config = Files.writeString(world.resolve("restore-test.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000099","name":"MB-Scout",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(world.toAbsolutePath().normalize().getFileName(), ID.value(), profile.id(),
                                camp.getX(), camp.getY(), camp.getZ()));
                return SessionManager.prepare(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        test.startSequence().thenWaitUntil(() -> test.assertTrue(loaded.isDone(), "Loading"))
                .thenExecute(() -> run(test, owner, camp, loaded.join().bind(server, Thread::startVirtualThread)));
    }

    private void run(GameTestHelper test, ServerPlayer owner, BlockPos camp, SessionManager manager) {
        var level = owner.level();
        var rules = level.getGameRules();
        boolean original = rules.get(GameRules.KEEP_INVENTORY);
        var away = Vec3.atBottomCenterOf(camp.east());
        var sequence = test.startSequence();
        manager.join(owner.getUUID(), ID);
        sequence.thenWaitUntil(() -> test.assertTrue(manager.state(ID) != SessionManager.State.JOINING, "Joining"))
                .thenExecute(() -> {
                    var bot = manager.body(ID).orElseThrow();
                    bot.snapTo(away, 0, 0);
                    bot.setHealth(7);
                    bot.getFoodData().setFoodLevel(9);
                    var pick = new ItemStack(Items.IRON_PICKAXE);
                    pick.setDamageValue(47);
                    bot.getInventory().setItem(0, pick);
                    manager.leave(owner.getUUID(), ID);
                    manager.join(owner.getUUID(), ID);
                }).thenWaitUntil(() -> test.assertValueEqual(manager.state(ID), SessionManager.State.ONLINE, "Injured rejoin"))
                .thenExecute(() -> {
                    var bot = manager.body(ID).orElseThrow();
                    test.assertValueEqual(bot.getHealth(), 7F, "Health");
                    test.assertValueEqual(bot.getFoodData().getFoodLevel(), 9, "Food");
                    test.assertValueEqual(bot.position(), away, "Saved position");
                    test.assertValueEqual(bot.getInventory().countItem(Items.IRON_PICKAXE), 1, "Pickaxes");
                    test.assertValueEqual(bot.getInventory().getItem(0).getDamageValue(), 47, "Damage");
                });
        for (boolean keep : new boolean[]{true, false}) {
            BlockPos respawn = keep ? camp.north() : camp;
            sequence.thenExecute(() -> {
                rules.set(GameRules.KEEP_INVENTORY, keep, level.getServer());
                var bot = manager.body(ID).orElseThrow();
                bot.setRespawnPosition(new ServerPlayer.RespawnConfig(
                        LevelData.RespawnData.of(level.dimension(), respawn, 0, 0), true), false);
                test.assertTrue(bot.connection.hasClientLoaded(), "Fake client did not finish loading");
                test.assertTrue(bot.hurtServer(level, level.damageSources().genericKill(), Float.MAX_VALUE),
                        "Lethal damage was rejected");
            }).thenWaitUntil(() -> {
                manager.tick();
                test.assertValueEqual(manager.state(ID), SessionManager.State.OFFLINE, "Death logout");
            });
            sequence.thenExecute(() -> {
                rules.set(GameRules.KEEP_INVENTORY, !keep, level.getServer());
                manager.join(owner.getUUID(), ID);
            }).thenWaitUntil(() -> test.assertTrue(manager.state(ID) != SessionManager.State.JOINING, "Changed rule"))
                    .thenExecute(() -> {
                        test.assertValueEqual(manager.state(ID), SessionManager.State.OFFLINE, "Changed keep rule");
                        rules.set(GameRules.KEEP_INVENTORY, keep, level.getServer());
                    });
            sequence.thenExecute(() -> manager.join(owner.getUUID(), ID))
                    .thenWaitUntil(() -> test.assertValueEqual(manager.state(ID), SessionManager.State.ONLINE, "Respawn"))
                    .thenExecute(() -> {
                        var bot = manager.body(ID).orElseThrow();
                        test.assertValueEqual(bot.blockPosition(), respawn, "Vanilla respawn point");
                        test.assertValueEqual(bot.getHealth(), bot.getMaxHealth(), "Respawn health");
                        test.assertValueEqual(bot.getFoodData().getFoodLevel(), 20, "Respawn food");
                        int carried = bot.getInventory().countItem(Items.IRON_PICKAXE);
                        int dropped = level.getEntitiesOfClass(ItemEntity.class, new AABB(camp).inflate(5)).stream()
                                .filter(e -> e.getItem().is(Items.IRON_PICKAXE)).mapToInt(e -> e.getItem().getCount()).sum();
                        test.assertValueEqual(carried, keep ? 1 : 0, "Kept pickaxes");
                        test.assertValueEqual(carried + dropped, 1, "Total pickaxes after death");
                    });
        }
        var server = level.getServer();
        var originalSpawn = server.getRespawnData();
        int originalRadius = rules.get(GameRules.RESPAWN_RADIUS);
        sequence.thenExecute(() -> {
            // With no bed, an obstructed world spawn cannot justify searching or generating another chunk.
            server.setRespawnData(LevelData.RespawnData.of(level.dimension(), camp.east(), 0, 0));
            rules.set(GameRules.RESPAWN_RADIUS, 0, server);
            test.setBlock(3, 1, 2, Blocks.STONE);
            var bot = manager.body(ID).orElseThrow();
            bot.setRespawnPosition(null, false);
            bot.hurtServer(level, level.damageSources().genericKill(), Float.MAX_VALUE);
        }).thenWaitUntil(() -> {
            manager.tick();
            test.assertValueEqual(manager.state(ID), SessionManager.State.OFFLINE, "No bed death");
        }).thenExecute(() -> manager.join(owner.getUUID(), ID))
                .thenWaitUntil(() -> test.assertTrue(manager.state(ID) != SessionManager.State.JOINING, "World spawn"))
                .thenExecute(() -> {
                    var status = manager.state(ID);
                    if (status != SessionManager.State.OFFLINE) manager.stop();
                    test.assertValueEqual(status, SessionManager.State.OFFLINE, "Obstructed world spawn");
                    test.setBlock(3, 1, 2, Blocks.AIR);
                    manager.join(owner.getUUID(), ID);
                }).thenWaitUntil(() -> test.assertValueEqual(manager.state(ID), SessionManager.State.ONLINE, "No bed"))
                .thenExecute(() -> {
                    test.assertValueEqual(manager.body(ID).orElseThrow().blockPosition(), camp.east(), "World spawn");
                    manager.stop();
                    server.setRespawnData(originalSpawn);
                    rules.set(GameRules.RESPAWN_RADIUS, originalRadius, server);
                    rules.set(GameRules.KEEP_INVENTORY, original, server);
                    owner.connection.onDisconnect(new DisconnectionDetails(Component.literal("Done")));
                }).thenSucceed();
    }
}
