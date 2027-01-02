package dev.minebot;

import carpet.fakes.ServerPlayerInterface;
import carpet.patches.FakeClientConnection;
import com.mojang.authlib.GameProfile;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.task.Step;
import dev.minebot.task.TaskSlot;
import dev.minebot.task.Ticket;
import dev.minebot.world.ActionGuard;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

public final class PlayerProtectionTest {
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000078"));
    private static final Step MINE = new Step("mine_iron", "pointed", 1);

    private static final class Human extends ServerPlayer {
        final List<String> inbox = new ArrayList<>();

        final SessionFixture fixture;

        Human(GameTestHelper test, BlockPos at, String name) throws ReflectiveOperationException {
            super(test.getLevel().getServer(), test.getLevel(), new GameProfile(UUID.randomUUID(), name),
                    ClientInformation.createDefault());
            fixture = new SessionFixture(test, this);
            snapTo(Vec3.atBottomCenterOf(at), 0, 0);
            level().getServer().getPlayerList().placeNewPlayer(new FakeClientConnection(PacketFlow.SERVERBOUND),
                    this, CommonListenerCookie.createInitial(getGameProfile(), false));
            setGameMode(GameType.SURVIVAL);
            connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            setOnGround(true);
        }

        @Override public void sendSystemMessage(net.minecraft.network.chat.Component message) {
            inbox.add(message.getString());
        }
    }

    @GameTest(environment = "minebot-gametest:protection", maxTicks = 400)
    public void protectBystanderBeforeOwnerOrder(GameTestHelper test) throws ReflectiveOperationException {
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        var camp = test.absolutePos(new BlockPos(2, 1, 2));
        for (int x = 1; x <= 3; x++)
            for (int z = 1; z <= 3; z++) test.setBlock(x, 0, z, Blocks.STONE);
        var owner = new Human(test, camp.west(), "Captain");
        var visitor = new Human(test, camp.east(), "Visitor");
        var observer = new Human(test, camp.north().east(), "Observer");
        var world = server.getWorldPath(LevelResource.ROOT);
        var ownerId = owner.getUUID();
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var config = Files.writeString(world.resolve("protection-test.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000078","name":"MB-Guard",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(world.toAbsolutePath().normalize().getFileName(), ID.value(), ownerId,
                                camp.getX(), camp.getY(), camp.getZ()));
                return SessionFixture.prepareSession(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        owner.fixture.whenActive(test, loaded, manager -> {
            owner.fixture.joinActive(ID);
            test.startSequence().thenWaitUntil(() -> test.assertTrue(manager.body(ID).isPresent(), "Joining"))
                    .thenExecuteAfter(4, () -> exercise(test, manager, camp, owner, visitor, observer));
        });
    }

    private static Ticket start(GameTestHelper test, TaskSlot slot, Step action) {
        var ticket = slot.begin(UUID.randomUUID());
        test.assertTrue(slot.accept(ticket, List.of(action)), "Could not start " + action.action());
        return ticket;
    }

    private static void exercise(GameTestHelper test, SessionManager manager, BlockPos camp,
                                 Human owner, Human visitor, Human observer) {
        var bot = manager.body(ID).orElseThrow();
        var slot = manager.task(ID).orElseThrow();
        var guard = manager.guard();
        var ore = camp.south().below();
        test.setBlock(2, 0, 3, Blocks.IRON_ORE);
        var mining = start(test, slot, MINE);
        var pack = ((ServerPlayerInterface) bot).getActionPack();
        pack.lookAt(Vec3.atCenterOf(ore).add(0, 0.49, 0));
        test.assertTrue(guard.allow(mining, ore, "aim"), "Safe ore refused " + slot.status());
        test.assertTrue(guard.allowEffect(mining, ore, ore, "break"), "Safe effect refused");
        visitor.snapTo(Vec3.atBottomCenterOf(ore.above()).add(0.72, 0, 0), 0, 0);
        owner.inbox.clear();
        visitor.inbox.clear();
        test.assertTrue(!guard.allow(mining, ore, "aim"), "Allowed mining under a player's heel");
        test.assertTrue(!slot.isCurrent(mining), "Danger did not retire old plan");
        test.assertValueEqual(visitor.inbox.size(), 1, "Missing support warning");
        test.assertValueEqual(owner.inbox.size(), 1, "Missing refusal");
        visitor.snapTo(Vec3.atBottomCenterOf(camp.east()), 0, 0);
        var bridge = start(test, slot, new Step("bridge", "pointed", 1));
        test.assertTrue(!guard.allowEffect(bridge, ore, ore.above(), "place"), "Sealed an adjacent exit");
        test.assertTrue(!slot.isCurrent(bridge), "Unsafe placement left plan active");
        manager.stop(owner.getUUID(), ID);
        owner.inbox.clear();
        visitor.inbox.clear();
        observer.inbox.clear();
        test.setBlock(3, 0, 2, Blocks.MAGMA_BLOCK);
        test.startSequence().thenExecuteAfter(2, () -> {
            test.assertValueEqual(guard.alert(ID), ActionGuard.Alert.PLAYER_DANGER, "Missing public danger");
            test.assertValueEqual(visitor.inbox.size(), 1, "Missing early bystander warning");
            test.assertTrue(owner.inbox.isEmpty(), "Unrelated bystander warning disclosed to owner");
        }).thenExecuteAfter(14, () -> {
            test.assertValueEqual(visitor.inbox.size(), 1, "Repeated bystander warning");
            test.assertTrue(owner.inbox.isEmpty(), "Unrelated bystander warning repeated to owner");
            test.assertTrue(observer.inbox.isEmpty(), "Warning leaked to uninvolved player");
            test.assertTrue(bot.zza == 0 && bot.blockPosition().equals(camp), "Moved while stopped");
            test.setBlock(3, 0, 2, Blocks.STONE);
        }).thenExecuteAfter(15, () -> incidents(test, manager, camp, owner, visitor, observer));
    }

    private static void hit(GameTestHelper test, ServerPlayer player) {
        GameTestApi.resetDamageTimers(player);
        float hp = player.getHealth();
        player.hurtServer(player.level(), player.damageSources().generic(), 1);
        test.assertTrue(player.getHealth() < hp, "Damage fixture failed");
    }

    private static void incidents(GameTestHelper test, SessionManager manager, BlockPos camp,
                                  Human owner, Human visitor, Human observer) {
        var slot = manager.task(ID).orElseThrow();
        var bot = manager.body(ID).orElseThrow();
        var pending = slot.begin(UUID.randomUUID());
        test.assertValueEqual(manager.guard().alert(ID), ActionGuard.Alert.NONE, "Old alert not cleared");
        visitor.inbox.clear();
        owner.inbox.clear();
        visitor.snapTo(Vec3.atBottomCenterOf(camp.east(10)), 0, 0);
        hit(test, visitor);
        visitor.snapTo(Vec3.atBottomCenterOf(camp.east()), 0, 0);
        visitor.setInvisible(true);
        hit(test, visitor);
        visitor.setInvisible(false);
        test.assertTrue(visitor.inbox.isEmpty() && owner.inbox.isEmpty(), "Remote or invisible alert");
        hit(test, visitor);
        test.assertTrue(visitor.inbox.isEmpty() && owner.inbox.isEmpty(), "Broadcast ordinary bystander damage");
        test.assertValueEqual(manager.guard().alert(ID), ActionGuard.Alert.NONE, "Ordinary hit became danger");
        test.assertValueEqual(slot.pending().orElseThrow(), pending, "Unrelated injury cancelled request");
        test.assertTrue(observer.inbox.isEmpty(), "Disclosed another player's injury");
        observer.inbox.clear();
        var sand = FallingBlockEntity.fall(bot.level(), camp.north().east().above(3),
                Blocks.SAND.defaultBlockState());
        manager.tick();
        test.assertValueEqual(observer.inbox.size(), 1, "Missed falling block");
        test.assertTrue(owner.inbox.isEmpty(), "Unrelated falling hazard reported to owner");
        manager.tick();
        test.assertValueEqual(observer.inbox.size(), 1, "Repeated falling block alert");
        sand.discard();
        var stopped = slot.outcome();
        owner.snapTo(Vec3.atBottomCenterOf(camp.west(10)), 0, 0);
        hit(test, owner);
        test.assertTrue(slot.pending().isEmpty(), "Remote owner damage did not cancel pending work");
        owner.snapTo(Vec3.atBottomCenterOf(camp.west()), 0, 0);
        test.assertValueEqual(manager.watch().capture(owner, ID).ownerHits(), 1L, "Lost owner hit");
        bot.setHealth(5);
        test.setBlock(2, 0, 2, Blocks.MAGMA_BLOCK);
        hit(test, bot);
        test.startSequence().thenExecuteAfter(3, () -> {
            test.assertValueEqual(slot.outcome(), stopped, "Damage cleared stop");
            test.assertTrue(bot.zza == 0 && bot.blockPosition().equals(camp), "Escape overrode stop");
            manager.waitHere(owner.getUUID(), ID);
        }).thenExecuteAfter(3, () -> {
            test.assertTrue(bot.zza == 0 && bot.blockPosition().equals(camp), "Escape overrode wait");
            test.setBlock(2, 0, 2, Blocks.STONE);
            bot.setHealth(20);
            start(test, slot, MINE);
        }).thenExecuteAfter(15, () -> {
            visitor.inbox.clear();
            visitor.snapTo(Vec3.atBottomCenterOf(camp.east()).add(0, 0, 0.16), 0, 0);
            visitor.setDeltaMovement(0, 0, 0.18);
            test.setBlock(3, 0, 3, Blocks.MAGMA_BLOCK);
            manager.tick();
            test.assertValueEqual(visitor.inbox.size(), 1, "Missed imminent step");
            visitor.setDeltaMovement(Vec3.ZERO);
            test.setBlock(3, 0, 3, Blocks.STONE);
            observer.inbox.clear();
            observer.snapTo(Vec3.atBottomCenterOf(camp.north().east().above(4)), 0, 0);
            observer.setOnGround(false);
            observer.setDeltaMovement(0, -0.4, 0);
            manager.tick();
            test.assertValueEqual(observer.inbox.size(), 1, "Missed visible drop");
            observer.snapTo(Vec3.atBottomCenterOf(camp.north().east()), 0, 0);
            observer.setDeltaMovement(Vec3.ZERO);
            observer.setOnGround(true);
            visitor.snapTo(Vec3.atBottomCenterOf(camp.south()), 0, 0);
            visitor.inbox.clear();
            var mine = start(test, slot, MINE);
            ((ServerPlayerInterface) bot).getActionPack().lookAt(Vec3.atCenterOf(camp.south().below()).add(0, 0.49, 0));
            test.assertTrue(!manager.guard().allow(mine, camp.south().below(), "aim"), "Aimed through visitor");
            test.assertValueEqual(visitor.inbox.size(), 1, "No warning for player on block ray");
            visitor.snapTo(Vec3.atBottomCenterOf(camp.east()), 0, 0);
            escape(test, manager, camp, owner, visitor);
        });
    }

    private static void escape(GameTestHelper test, SessionManager manager, BlockPos camp, Human owner, Human visitor) {
        var bot = manager.body(ID).orElseThrow();
        manager.task(ID).orElseThrow().interrupt("fixture idle");
        // East and west are occupied, north is unsupported, south starts blocked.
        test.setBlock(2, 0, 1, Blocks.AIR);
        test.setBlock(2, 1, 3, Blocks.STONE);
        owner.inbox.clear();
        test.setBlock(2, 0, 2, Blocks.MAGMA_BLOCK);
        test.startSequence().thenExecuteAfter(4, () -> {
            test.assertTrue(bot.zza == 0 && bot.blockPosition().equals(camp), "Escaped into danger");
            test.assertTrue(owner.inbox.size() == 2 && owner.inbox.getFirst().contains("hot footing")
                    && owner.inbox.getLast().contains("HP 19/20"), "Expected imminent heat then actual injury " + owner.inbox);
            test.setBlock(2, 1, 3, Blocks.AIR);
            // The only exit changes after the monitor but before Carpet consumes the input.
            var failures = new ArrayList<String>();
            var here = bot.position();
            manager.guard().tick(ID);
            test.setBlock(2, 0, 3, Blocks.AIR);
            bot.level().tickNonPassenger(bot);
            if (bot.zza != 0 || !bot.position().equals(here)) failures.add("lost destination floor");
            test.setBlock(2, 0, 3, Blocks.IRON_ORE);
            manager.guard().tick(ID);
            visitor.snapTo(Vec3.atBottomCenterOf(camp.south()), 0, 0);
            bot.level().tickNonPassenger(bot);
            if (bot.zza != 0 || !bot.position().equals(here)) failures.add("occupied destination");
            visitor.snapTo(Vec3.atBottomCenterOf(camp.east()), 0, 0);
            test.assertTrue(failures.isEmpty(), "Stale escape input after " + failures);
        }).thenExecuteAfter(3, () -> {
            test.assertTrue(bot.zza > 0 && bot.getZ() > camp.getZ() + 0.5
                    && bot.getZ() < camp.getZ() + 1, "Expected controlled walking");
        }).thenExecuteAfter(24, () -> {
            test.assertTrue(bot.blockPosition().equals(camp.south()) && bot.zza == 0, "Did not finish one step");
            test.assertTrue(bot.getInventory().isEmpty(), "Unexpected supplies");
            test.assertValueEqual(owner.inbox.size(), 2, "Repeated self warning " + owner.inbox);
            // With the hot floor gone, only a threatened player's path calls for giving way.
            test.setBlock(2, 0, 2, Blocks.STONE);
            test.setBlock(3, 0, 3, Blocks.MAGMA_BLOCK);
            visitor.snapTo(Vec3.atBottomCenterOf(camp.east().south()), 0, 0);
            visitor.setDeltaMovement(-0.48, 0, 0);
            manager.tick();
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(bot.zza > 0, "Blocked the threatened player's exit");
            manager.stop(owner.getUUID(), ID);
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(bot.zza == 0 && bot.xxa == 0, "Sidestep survived emergency stop");
            test.setBlock(3, 0, 3, Blocks.STONE);
            visitor.setDeltaMovement(Vec3.ZERO);
            visitor.snapTo(Vec3.atBottomCenterOf(camp.east().south()), 0, 0);
        }).thenExecuteAfter(15, () -> transitions(test, manager, camp, owner, visitor));
    }

    private static void transitions(GameTestHelper test, SessionManager manager, BlockPos camp,
                                    Human owner, Human visitor) {
        var bot = manager.body(ID).orElseThrow();
        var failures = new ArrayList<String>();
        // Exercise the level-change callback twice, as on leaving the overworld and returning.
        for (var hold : List.<Runnable>of(() -> manager.stop(owner.getUUID(), ID),
                () -> manager.waitHere(owner.getUUID(), ID))) {
            hold.run();
            var before = manager.task(ID).orElseThrow();
            var expected = before.outcome();
            var pending = before.begin(UUID.randomUUID());
            manager.onTransition(owner, "changed dimension");
            manager.onTransition(owner, "changed dimension");
            var after = manager.task(ID).orElseThrow();
            test.assertTrue(!after.accept(pending, List.of(MINE)) && !before.accept(pending, List.of(MINE)),
                    "Cross-dimension request survived");
            if (!after.held() || !after.outcome().equals(expected)) failures.add("lost " + expected.reason());
        }
        owner.inbox.clear();
        visitor.inbox.clear();
        hit(test, visitor);
        hit(test, visitor);
        test.assertTrue(visitor.inbox.isEmpty() && owner.inbox.isEmpty(), "Repeated ordinary damage callback");
        test.startSequence().thenExecuteAfter(4, () -> {
            var sand = FallingBlockEntity.fall(bot.level(), camp.east().south().above(3),
                    Blocks.SAND.defaultBlockState());
            manager.tick();
            manager.tick();
            sand.discard();
            if (visitor.inbox.size() != 1 || !owner.inbox.isEmpty()) failures.add("wrong falling hazard recipients");
        }).thenExecuteAfter(15, () -> {
            var slot = manager.task(ID).orElseThrow();
            var bridge = start(test, slot, new Step("bridge", "pointed", 1));
            test.assertTrue(slot.awaitConfirmation(bridge), "Bridge preview fixture failed");
            test.assertTrue(owner.inbox.isEmpty(), "Idle owner received unrelated warning " + owner.inbox);
            visitor.inbox.clear();
            test.setBlock(3, 0, 3, Blocks.MAGMA_BLOCK);
            visitor.setDeltaMovement(-0.48, 0, 0);
            manager.tick();
        }).thenExecuteAfter(2, () -> {
            if (bot.zza <= 0 || !manager.task(ID).orElseThrow().plan().isEmpty()) failures.add("preview blocked yield");
            if (owner.inbox.size() != 1 || !owner.inbox.getFirst().contains("MB-Guard")
                    || !owner.inbox.getFirst().contains("stopped to give way")
                    || !owner.inbox.getFirst().contains("hot footing")
                    || !owner.inbox.getFirst().contains("Placed 0 of 1"))
                failures.add("missing or repeated private yield receipt " + owner.inbox);
            if (visitor.inbox.size() != 1 || !visitor.inbox.getFirst().contains("hot footing")
                    || visitor.inbox.getFirst().contains("stopped") || visitor.inbox.getFirst().contains("Placed"))
                failures.add("unexpected public yield details " + visitor.inbox);
            manager.stop(owner.getUUID(), ID);
            test.assertTrue(failures.isEmpty(), "Protection regressions " + failures);
        }).thenSucceed();
    }

    @GameTest(environment = "minebot-gametest:injury", maxTicks = 700)
    public void routeDamageByBody(GameTestHelper test) throws ReflectiveOperationException {
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        var center = test.absolutePos(new BlockPos(4, 25, 4));
        for (var floor : BlockPos.betweenClosed(center.offset(-3, -1, -3), center.offset(3, -1, 3)))
            test.getLevel().setBlockAndUpdate(floor, Blocks.STONE.defaultBlockState());
        var owner = new Human(test, center, "Leader");
        var visitor = new Human(test, center.south(2), "Scout");
        var world = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        var ownerId = owner.getUUID();
        var team = new ArrayList<BotId>();
        var records = new ArrayList<String>();
        for (int i = 0; i < 3; i++) {
            var id = new BotId(UUID.randomUUID());
            team.add(id);
            records.add(RestoreTest.registration(id, world, ownerId, center.offset(-2 + 2 * i, 0, -1)));
        }
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var config = Files.writeString(world.resolve("injury.json"),
                        "{\"bots\":[" + String.join(",", records) + "]}");
                return SessionFixture.prepareSession(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        owner.fixture.whenActive(test, loaded, manager -> {
            manager.registry().setLimit(ownerId, 3).toCompletableFuture().join();
            manager.registry().rename(ownerId, team.get(0), "Nova");
            manager.registry().rename(ownerId, team.get(1), "Orion");
            var sequence = test.startSequence();
            for (var id : team)
                sequence.thenExecute(() -> owner.fixture.joinActive(id))
                        .thenWaitUntil(() -> test.assertTrue(manager.body(id).isPresent(), "Joining team"));
            sequence.thenExecuteAfter(6, () -> {
                manager.runner().issueTogether(ownerId, team, "follow");
                owner.getFoodData().setFoodLevel(14);
                owner.inbox.clear();
                visitor.inbox.clear();
                hit(test, visitor);
                hit(test, owner);
            });
            for (int i = 1; i < 5; i++) sequence.thenExecuteAfter(90, () -> hit(test, owner));
            sequence.thenExecuteAfter(1, () -> teamWarnings(test, manager, team, owner, visitor))
                    .thenExecuteAfter(4, () -> injuries(test, manager, team, owner))
                    .thenExecuteAfter(5, () -> {
                        test.assertTrue(owner.inbox.size() == 4 && visitor.inbox.isEmpty(),
                                "Repeated low health or leaked notice " + owner.inbox + visitor.inbox);
                        manager.body(team.getFirst()).orElseThrow().setHealth(7);
                    })
                    .thenExecuteAfter(2, () -> {
                        hit(test, manager.body(team.getFirst()).orElseThrow());
                        test.assertTrue(owner.inbox.size() == 5 && owner.inbox.getLast().contains("Nova")
                                && owner.inbox.getLast().contains("HP 6/20"), "Missed second low after healing " + owner.inbox);
                    })
                    .thenExecuteAfter(5, () -> escalation(test, manager, team, owner, visitor))
                    .thenSucceed();
        });
    }

    private static void teamWarnings(GameTestHelper test, SessionManager manager, List<BotId> team,
                                     Human owner, Human visitor) {
        test.assertTrue(owner.inbox.isEmpty() && visitor.inbox.isEmpty(),
                "Ordinary damage broadcast " + owner.inbox + visitor.inbox);
        for (var id : team) {
            var scene = manager.watch().capture(owner, id);
            test.assertTrue(scene.ownerHits() == 5 && scene.bodyHits() == 0
                    && manager.body(id).orElseThrow().getHealth() == 20, "Misattributed hit");
            test.assertTrue(manager.task(id).orElseThrow().continuousFollow(), "Lost direct follow");
            test.assertValueEqual(manager.guard().alert(id), ActionGuard.Alert.NONE, "False danger");
        }
        var sand = FallingBlockEntity.fall(owner.level(), visitor.blockPosition().above(3),
                Blocks.SAND.defaultBlockState());
        for (var id : team) manager.guard().tick(id);
        sand.discard();
        test.assertTrue(visitor.inbox.size() == 1 && visitor.inbox.getFirst().contains("falling block")
                && owner.inbox.isEmpty(), "One visible threat, three observers " + visitor.inbox + owner.inbox);
        visitor.inbox.clear();
        var first = manager.task(team.getFirst()).orElseThrow();
        var follow = first.active().orElseThrow();
        var delayed = first.begin(UUID.randomUUID());
        hit(test, owner);
        test.assertTrue(first.isCurrent(follow) && !first.accept(delayed, List.of(MINE)),
                "Owner hit must cancel pending work without dropping direct follow");
        test.assertTrue(owner.inbox.size() == 1 && owner.inbox.getFirst().contains("stopped"),
                "Missing private cancellation " + owner.inbox);
        owner.inbox.clear();
        var overhead = FallingBlockEntity.fall(owner.level(), owner.blockPosition().above(3),
                Blocks.SAND.defaultBlockState());
        for (var id : team) manager.guard().tick(id);
        test.assertTrue(owner.inbox.size() == 1 && owner.inbox.getFirst().contains("falling block"),
                "Repeated danger to the same owner " + owner.inbox);
        var order = start(test, first, MINE);
        manager.guard().tick(team.getFirst());
        test.assertTrue(!first.isCurrent(order) && owner.inbox.size() == 2
                && owner.inbox.getLast().contains("Nova") && owner.inbox.getLast().contains("stopped"),
                "Active hazard suppressed a new stop " + owner.inbox);
        overhead.discard();
        owner.inbox.clear();
    }

    private static void injuries(GameTestHelper test, SessionManager manager, List<BotId> team,
                                 Human owner) {
        var nova = manager.body(team.get(0)).orElseThrow();
        var orion = manager.body(team.get(1)).orElseThrow();
        nova.getFoodData().setFoodLevel(14);
        orion.getFoodData().setFoodLevel(14);
        nova.setHealth(15);
        hit(test, nova);
        orion.setHealth(19);
        hit(test, orion);
        hit(test, nova);
        test.assertTrue(owner.inbox.size() == 2 && owner.inbox.get(0).contains("Nova")
                && owner.inbox.get(0).contains("HP 14/20") && owner.inbox.get(1).contains("Orion")
                && owner.inbox.get(1).contains("HP 18/20"), "Swapped or repeated injury " + owner.inbox);
        var slot = manager.task(team.get(0)).orElseThrow();
        var work = start(test, slot, MINE);
        hit(test, nova);
        test.assertTrue(!slot.isCurrent(work) && owner.inbox.size() == 3
                && owner.inbox.getLast().contains("Nova") && owner.inbox.getLast().contains("stopped"),
                "Debounce suppressed the private stop receipt " + owner.inbox);
        nova.setHealth(7);
        hit(test, nova);
        test.assertTrue(owner.inbox.size() == 4 && owner.inbox.getLast().contains("Nova")
                && owner.inbox.getLast().contains("HP 6/20"), "Missing immediate escalation " + owner.inbox);
    }

    private static void escalation(GameTestHelper test, SessionManager manager, List<BotId> team,
                                   Human owner, Human visitor) {
        test.assertTrue(owner.inbox.size() == 5 && visitor.inbox.isEmpty(),
                "Repeated low health or leaked notice " + owner.inbox + visitor.inbox);
        var orion = manager.body(team.get(1)).orElseThrow();
        GameTestApi.resetDamageTimers(orion);
        test.assertTrue(orion.hurtServer(orion.level(), orion.damageSources().fall(), 1)
                && owner.inbox.size() == 6 && owner.inbox.getLast().contains("Orion")
                && owner.inbox.getLast().contains("HP 17/20"), "Distinct cause suppressed " + owner.inbox);
        var nova = manager.body(team.get(0)).orElseThrow();
        test.assertTrue(nova.hurtServer(nova.level(), nova.damageSources().genericKill(), Float.MAX_VALUE),
                "Lethal damage rejected");
        manager.onDeath(nova);
        manager.onDamage(nova);
        test.assertValueEqual(owner.inbox.stream().filter(s -> s.contains("Nova") && s.contains("HP 0/20")).count(),
                1L, "Missing or repeated death receipt " + owner.inbox);
        test.assertTrue(visitor.inbox.stream().noneMatch(s -> s.contains("HP ")), "Private injury leaked");
    }
}
