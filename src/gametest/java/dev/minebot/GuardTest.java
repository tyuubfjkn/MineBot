package dev.minebot;

import carpet.fakes.ServerPlayerInterface;
import carpet.patches.FakeClientConnection;
import com.mojang.authlib.GameProfile;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.task.Step;
import dev.minebot.task.TaskSlot;
import dev.minebot.task.Ticket;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

public final class GuardTest {
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000077"));
    private static final List<Step> FOLLOW = List.of(new Step("follow", "owner", 0));
    private static final List<Step> MINE = List.of(new Step("mine_iron", "pointed", 1));

    @GameTest(environment = "minebot-gametest:guard", maxTicks = 400)
    public void dangerInterruptsOnlyAffectedTask(GameTestHelper test) {
        var level = test.getLevel();
        var server = level.getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        var camp = test.absolutePos(new BlockPos(2, 1, 1));
        for (int x = 1; x <= 3; x++) {
            for (int z = 1; z <= 3; z++) test.setBlock(x, 0, z, Blocks.STONE);
        }
        var messages = new ArrayList<String>();
        var profile = new GameProfile(UUID.randomUUID(), "Teacher");
        var owner = new ServerPlayer(server, level, profile, ClientInformation.createDefault()) {
            @Override public void sendSystemMessage(Component message) {
                messages.add(message.getString());
            }
        };
        owner.snapTo(Vec3.atBottomCenterOf(camp.west()), 0, 0);
        server.getPlayerList().placeNewPlayer(new FakeClientConnection(PacketFlow.SERVERBOUND), owner,
                CommonListenerCookie.createInitial(profile, false));
        owner.setGameMode(GameType.SURVIVAL);
        owner.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        owner.setOnGround(true);
        var world = server.getWorldPath(LevelResource.ROOT);
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var config = Files.writeString(world.resolve("guard-test.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000077","name":"MB-Watch",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(world.toAbsolutePath().normalize().getFileName(), ID.value(), profile.id(),
                                camp.getX(), camp.getY(), camp.getZ()));
                return SessionFixture.prepareSession(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        test.startSequence().thenWaitUntil(() -> test.assertTrue(loaded.isDone(), "Loading"))
                .thenExecute(() -> {
                    var manager = MineBot.activate(server, loaded.join());
                    manager.join(profile.id(), ID);
                    test.startSequence().thenWaitUntil(() -> test.assertTrue(manager.body(ID).isPresent(), "Joining"))
                            .thenExecute(checked(owner, () -> exercise(test, owner, camp, manager, messages)));
                });
    }

    private static Ticket start(GameTestHelper test, TaskSlot task, List<Step> plan) {
        var ticket = task.begin(UUID.randomUUID());
        test.assertTrue(task.accept(ticket, plan), "Task not started");
        return ticket;
    }

    private static void hurt(GameTestHelper test, ServerPlayer player) {
        player.setInvulnerableTime(0);
        player.damageCooldownTime = 0;
        float before = player.getHealth();
        player.hurtServer(player.level(), player.damageSources().generic(), 1);
        test.assertTrue(player.getHealth() < before, "Fixture damage did not land");
    }

    private static void exercise(GameTestHelper test, ServerPlayer owner, BlockPos camp,
                                 SessionManager manager, List<String> messages) {
        var bot = manager.body(ID).orElseThrow();
        var task = manager.task(ID).orElseThrow();
        var pack = ((ServerPlayerInterface) bot).getActionPack();
        var watch = manager.watch();
        var guard = manager.guard();
        var next = camp.south();
        try {
            watch.capture(bot, ID);
            test.fail("Wrong owner captured terrain");
        } catch (IllegalArgumentException expected) { }
        messages.clear();
        var follow = start(test, task, FOLLOW);
        test.assertTrue(!guard.allow(follow, camp, "move"), "Renewed movement on a reached waypoint");
        var pending = task.begin(UUID.randomUUID());
        var mob = test.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 12, 1, 1);
        mob.hurtServer(bot.level(), mob.damageSources().generic(), 1);
        mob.discard();
        owner.snapTo(Vec3.atBottomCenterOf(camp.west().south()), 90, 0);
        test.assertTrue(guard.allow(follow, next, "move"), "Safe step refused");
        pack.look(0, 0).setForward(0.05F);
        test.runAfterDelay(1, checked(owner, () -> {
            test.assertTrue(bot.zza > 0, "No running input");
            test.assertTrue(task.isCurrent(follow), "Unrelated event changed running task");
            test.assertValueEqual(task.pending().orElseThrow(), pending, "Unrelated event changed request");
            test.assertTrue(messages.isEmpty(), "Unrelated event warned");
            hurt(test, owner);
            test.assertTrue(!task.accept(pending, MINE), "Owner damage allowed pending construction");
            test.assertTrue(task.plan().isEmpty(), "Owner damage left unsafe input");
            test.assertValueEqual(messages.size(), 1, "Owner damage warnings");
            test.runAfterDelay(1, checked(owner, () -> {
                test.assertTrue(bot.zza == 0, "Held movement survived interruption");
                var mining = start(test, task, MINE);
                hurt(test, bot);
                task.runIfCurrent(mining, () -> test.fail("Hit companion could still work"));
                test.assertTrue(task.plan().isEmpty(), "Hit companion kept work");
                test.assertValueEqual(messages.size(), 2, "Companion damage warnings");
                var scene = watch.capture(owner, ID);
                test.assertValueEqual(scene.bodyHits(), 1L, "Companion hits");
                test.assertValueEqual(scene.ownerHits(), 1L, "Owner hits");
                test.assertValueEqual(scene.owner(), owner.position(), "Stale destination");
                test.assertTrue(scene.terrain().containsKey(next) && scene.terrain().size() < 512,
                        "Expected a local terrain batch");
                try {
                    scene.terrain().clear();
                    test.fail("Mutable snapshot");
                } catch (UnsupportedOperationException expected) { }
                test.assertTrue(task.pending().isEmpty(), "Unexpected pending work");
                var movement = start(test, task, FOLLOW);
                test.assertTrue(!guard.allow(follow, next, "move"), "Stale ticket");
                test.assertTrue(guard.allow(movement, next, "move"), "Safe step refused after hit");
                pack.setForward(0.05F);
                messages.clear();
                test.setBlock(2, 1, 2, Blocks.LAVA);
                test.runAfterDelay(2, checked(owner, () -> {
                    test.assertTrue(bot.zza == 0, "Held input walked into lava");
                    test.assertTrue(!guard.allow(movement, next, "move"), "Unsafe step");
                    test.assertTrue(!scene.terrain().get(next).hazard(), "Snapshot changed with world");
                    var fresh = watch.capture(owner, ID);
                    test.assertTrue(fresh.terrain().get(next).hazard(), "Missed lava on next observation");
                    test.assertTrue(fresh.terrain().size() > scene.terrain().size(), "Terrain did not advance");
                    test.runAfterDelay(8, checked(owner, () -> {
                        test.assertValueEqual(messages.size(), 1, "Repeated danger warnings");
                        test.setBlock(2, 1, 2, Blocks.AIR);
                        aim(test, owner, camp, manager, messages);
                    }));
                }));
            }));
        }));
    }

    private static void aim(GameTestHelper test, ServerPlayer owner, BlockPos camp, SessionManager manager,
                            List<String> messages) {
        var guard = manager.guard();
        var slot = manager.task(ID).orElseThrow();
        var bot = manager.body(ID).orElseThrow();
        var target = camp.south(2);
        test.setBlock(2, 1, 3, Blocks.IRON_ORE);
        var mining = start(test, slot, MINE);
        var pack = ((ServerPlayerInterface) bot).getActionPack();
        test.assertTrue(guard.allow(mining, camp.south(), "move"), "Approach refused");
        pack.setForward(0.3F).onUpdate();
        test.assertTrue(bot.zza > 0, "No approach input");
        pack.lookAt(Vec3.atCenterOf(target));
        test.assertTrue(guard.allow(mining, target, "aim"), "Clear aim refused");
        pack.onUpdate();
        boolean movedDuringAim = bot.zza != 0;
        owner.snapTo(Vec3.atBottomCenterOf(camp.south()), 0, 0);
        messages.clear();
        if (guard.allow(mining, target, "aim")) test.fail("Allowed attack through player");
        test.assertTrue(slot.plan().isEmpty(), "Blocked aim kept work");
        test.assertValueEqual(messages.size(), 1, "Blocked aim warnings");
        var walk = start(test, slot, FOLLOW);
        test.assertTrue(!guard.allow(walk, camp.south(), "move"), "Walked through player");
        test.assertTrue(slot.isCurrent(walk), "No opportunity to reroute");
        owner.snapTo(Vec3.atBottomCenterOf(camp.west()), 0, 0);
        test.assertTrue(guard.allow(walk, camp.south(), "move"), "Could not retry safe step");
        test.setBlock(2, 0, 2, Blocks.AIR);
        test.assertTrue(!guard.allow(walk, camp.south(), "move"), "Unsupported step");
        slot.waitHere();
        var waiting = slot.outcome();
        hurt(test, bot);
        test.assertValueEqual(slot.outcome(), waiting, "Hit overrode explicit wait");
        slot.stop();
        var stopped = slot.outcome();
        hurt(test, owner);
        test.assertValueEqual(slot.outcome(), stopped, "Hit overrode explicit stop");
        var pending = slot.begin(UUID.randomUUID());
        hurt(test, bot);
        test.assertTrue(!slot.accept(pending, MINE), "Pending work survived companion damage");
        test.assertValueEqual(slot.outcome(), stopped, "Pending work released stop on damage");
        var old = start(test, slot, FOLLOW);
        manager.onTransition(owner, "changed dimension");
        test.assertTrue(!guard.allow(old, camp, "move"), "Previous session still active");
        test.assertValueEqual(manager.watch().capture(owner, ID).bodyHits(), 0L, "Leaked damage history");
        test.setBlock(2, 0, 2, Blocks.STONE);
        test.setBlock(2, 1, 3, Blocks.LAVA);
        var late = start(test, manager.task(ID).orElseThrow(), FOLLOW);
        test.assertTrue(guard.allow(late, camp.south(), "move"), "Initial stone step refused");
        pack.look(0, 0).setForward(0.45F);
        test.setBlock(2, 0, 2, Blocks.PACKED_ICE);
        guard.beforeInput(ID, bot);
        pack.onUpdate();
        test.assertTrue(bot.zza == 0 && !guard.allow(late, camp.south(), "move"),
                "Late packed ice replacement retained walking input");
        test.setBlock(2, 0, 2, Blocks.STONE);
        var route = start(test, manager.task(ID).orElseThrow(), FOLLOW);
        double before = bot.getZ();
        test.assertTrue(guard.allow(route, camp.south(), "move"), "Single step refused");
        pack.look(0, 0).setForward(0.45F);
        test.runAfterDelay(1, checked(owner, () -> {
            double after = bot.getZ();
            test.assertTrue(after > before && bot.zza > 0, "First permitted input did not move");
            test.runAfterDelay(1, checked(owner, () -> {
                test.assertTrue(bot.zza == 0 && bot.getZ() > after, "Expected inertia only on second tick");
                approach(test, manager, owner, camp.south(), route, movedDuringAim, 0);
            }));
        }));
    }

    private static void approach(GameTestHelper test, SessionManager manager, ServerPlayer owner,
                                 BlockPos waypoint, Ticket route, boolean movedDuringAim, int ticks) {
        var bot = manager.body(ID).orElseThrow();
        test.assertTrue(ticks < 25, "Could not approach waypoint");
        test.assertTrue(manager.guard().allow(route, waypoint, "move"), "Safe approach refused");
        ((ServerPlayerInterface) bot).getActionPack().look(0, 0).setForward(0.45F);
        test.runAfterDelay(1, checked(owner, () -> {
            if (!bot.blockPosition().equals(waypoint)) {
                approach(test, manager, owner, waypoint, route, movedDuringAim, ticks + 1);
                return;
            }
            test.assertTrue(bot.zza > 0 && ticks > 0, "Did not sustain movement through renewals");
            test.runAfterDelay(4, checked(owner, () -> {
                test.assertTrue(!movedDuringAim && bot.zza == 0,
                        "Movement leaked during aim=" + movedDuringAim + ", after waypoint=" + (bot.zza != 0));
                test.assertTrue(bot.blockPosition().equals(waypoint) && !bot.isInLava(), "Overshot into lava");
                test.assertTrue(manager.task(ID).orElseThrow().isCurrent(route), "Pause cancelled route");
                finish(owner);
                test.succeed();
            }));
        }));
    }

    private static Runnable checked(ServerPlayer owner, Runnable check) {
        return () -> {
            try {
                check.run();
            } catch (Throwable failure) {
                finish(owner);
                throw failure;
            }
        };
    }

    private static void finish(ServerPlayer owner) {
        MineBot.deactivate(owner.level().getServer());
        owner.connection.onDisconnect(new DisconnectionDetails(Component.literal("Test logout")));
    }
}
