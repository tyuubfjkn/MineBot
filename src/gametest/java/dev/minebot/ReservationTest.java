package dev.minebot;

import dev.minebot.OverheadTest.Viewer;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.MineBotCommand;
import dev.minebot.nav.FollowTask;
import dev.minebot.skill.MiningDrops;
import dev.minebot.task.Outcome.State;
import dev.minebot.task.Step;
import dev.minebot.team.Reservations;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class ReservationTest {
    private static final BotId MINER = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000221"));
    private static final BotId NOVA = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000222"));
    private Viewer owner;
    private List<CompletableFuture<String>> attempts;
    private GameTestHelper test;

    @GameTest(environment = "minebot-gametest:reservation", maxTicks = 1200)
    public void oneBlockOneOwner(GameTestHelper test) throws ReflectiveOperationException {
        this.test = test;
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        var camp = test.absolutePos(new BlockPos(6, 78, 8)).immutable();
        var ore = camp.south(3);
        for (var pos : BlockPos.betweenClosed(camp.offset(-6, -1, -4), camp.offset(6, -1, 14)))
            test.getLevel().setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
        test.getLevel().setBlockAndUpdate(ore, Blocks.IRON_ORE.defaultBlockState());
        owner = new Viewer(test, camp.west(2), "WorkLeader");
        var ownerId = owner.player.getUUID();
        var world = server.getWorldPath(LevelResource.ROOT);
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var dir = Files.createDirectory(world.resolve("reservation"));
                var level = world.toAbsolutePath().normalize().getFileName();
                var config = Files.writeString(dir.resolve("bots.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000221","name":"MB-Lead",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}},
                         {"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000222","name":"MB-Mate",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}},
                         {"world":"%s","id":"00000000-0000-4000-8000-000000000225","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000225","name":"MB-Spare",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(level, MINER.value(), ownerId, camp.getX(), camp.getY(), camp.getZ(),
                                level, NOVA.value(), ownerId, camp.getX() + 2, camp.getY(), camp.getZ(),
                                level, ownerId, camp.getX() + 4, camp.getY(), camp.getZ()));
                Files.writeString(dir.resolve("policy.json"), """
                        {"enableAI":false,"allowedWorlds":["%s"],
                         "allowedRegions":[{"world":"%s","dimension":"minecraft:overworld",
                         "min":[%d,%d,%d],"max":[%d,%d,%d]}],"deniedRegions":[]}
                        """.formatted(level, level, camp.getX() - 6, camp.getY() - 1, camp.getZ() - 4,
                                camp.getX() + 6, camp.getY() + 2, camp.getZ() + 6));
                return SessionFixture.prepareSession(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        owner.fixture.whenActive(test, loaded, sessions ->
                owner.fixture.loadCourse(test, camp.offset(-6, 0, -4), camp.offset(6, 0, 14))
                        .thenExecuteAfter(1, () -> {
                            sessions.registry().setLimit(ownerId, 3).toCompletableFuture().join();
                            owner.fixture.joinActive(MINER);
                        })
                        .thenWaitUntil(() -> test.assertTrue(sessions.body(MINER).isPresent(), "Joining lead"))
                        .thenExecuteAfter(3, () -> {
                            // The first available worker samples the vein only after the offline worker's share.
                            attempts = DelayedPlanTest.enroll(owner);
                            var first = sessions.task(MINER).orElseThrow();
                            command("MB-Lead {Please follow me.}", 1);
                            var pending = first.pending().orElseThrow();
                            owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
                            command("MB-Mate,MB-Lead {mine iron 2}", 0);
                            test.assertTrue(first.pending().filter(pending::equals).isPresent()
                                    && !attempts.getLast().isCancelled(), "Lost harmless request " + owner.message);
                            test.assertTrue(first.active().isEmpty() && sessions.reservations().size() == 0,
                                    "Offline teammate caused a partial order");
                            owner.fixture.joinActive(NOVA);
                            command("all {stop}", 1);
                        })
                        .thenWaitUntil(() -> test.assertTrue(sessions.body(NOVA).isPresent(), "Joining mate"))
                        .thenExecuteAfter(3, () -> exercise(sessions, camp, ore)));
    }

    private void command(String order, int expected) {
        test.assertValueEqual(DelayedPlanTest.ticketOrFixed(owner, order), expected, order + " -> " + owner.message);
    }

    private void reassignSameOre(SessionManager sessions, BlockPos ore, BlockPos other) {
        var lead = sessions.task(MINER).orElseThrow();
        var mate = sessions.task(NOVA).orElseThrow();
        owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
        command("MB-Mate {mine iron 1}", 1);
        var holder = mate.active().orElseThrow();

        // The unmentioned miner still owns the site. Nobody can take this batch.
        command("MB-Lead {Please follow me.}", 1);
        var pending = lead.pending().orElseThrow();
        String withoutMate = "MB-Lead,MB-Spare {mine iron 1}";
        command(withoutMate, 0);
        test.assertTrue(lead.pending().filter(pending::equals).isPresent() && !attempts.getLast().isCancelled(),
                "Rejected batch cancelled a harmless follow");
        test.assertTrue(sessions.reservations().owns(holder, ore), "Stole an unnamed miner's site");
        attempts.getLast().complete("""
                {"plans":{"b1":[{"action":"follow","target":"owner","count":0}]}}""");
        sessions.requests().tick();
        test.assertTrue(lead.isCurrent(pending), "Preserved follow never ran");

        owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(other));
        command("MB-Lead {mine iron 1}", 1);
        var original = lead.active().orElseThrow();
        owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
        command(withoutMate, 0);
        test.assertTrue(lead.isCurrent(original) && sessions.reservations().owns(original, other)
                && sessions.reservations().owns(holder, ore), "An offline teammate cancelled an existing task");
        // Exercise the reservation collision separately, with only online participants.
        command("MB-Lead {mine iron 1}", 0);
        test.assertTrue(lead.isCurrent(original) && sessions.reservations().owns(original, other)
                && sessions.reservations().owns(holder, ore) && sessions.reservations().size() == 2,
                "Invalid order withdrew a valid claim");
        command("MB-Lead {bridge 3}", 0);
        test.assertTrue(lead.isCurrent(original) && sessions.reservations().owns(original, other),
                "Invalid bridge preview cancelled the old action");

        // Now name the holder as well. Its old claim must not block the assigned miner.
        command("MB-Lead {Please follow me.}", 1);
        command("MB-Lead,MB-Mate {mine iron 1}", 1);
        test.assertTrue(owner.message.lines().anyMatch(line -> line.startsWith("MB-Mate") && line.contains("stopped")),
                owner.message);
        test.assertTrue(lead.pending().isEmpty() && attempts.getLast().isCancelled()
                && sessions.reservations().owns(lead.active().orElseThrow(), ore)
                && mate.active().isEmpty() && sessions.reservations().size() == 1, "Wrong owner after handoff");
        command("MB-Lead {stop}", 1);
    }

    private void unassigned(SessionManager sessions, BlockPos ore) {
        var first = sessions.task(MINER).orElseThrow();
        var second = sessions.task(NOVA).orElseThrow();
        var other = ore.west(4);
        test.getLevel().setBlockAndUpdate(other, Blocks.IRON_ORE.defaultBlockState());
        reassignSameOre(sessions, ore, other);
        String team = "MB-Lead,MB-Mate {mine iron 1}";
        for (int total : List.of(1, 2)) {
            owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(other));
            command("MB-Mate {mine iron 1}", 1);
            var old = second.active().orElseThrow();
            test.assertTrue(sessions.reservations().owns(old, other), "Missing original claim");
            owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
            command("MB-Lead,MB-Mate {mine iron " + total + "}", 1);
            test.assertTrue(second.active().isEmpty() && !sessions.reservations().owns(old, other),
                    "Unassigned miner retained the old claim " + owner.message);
            test.assertTrue(owner.message.contains("MB-Mate · No ore assigned.") && owner.message.contains("stopped"),
                    owner.message);
            test.assertTrue(sessions.reservations().owns(first.active().orElseThrow(), ore), "Lost lead claim");
            test.assertValueEqual(sessions.reservations().size(), 1, "Old site leaked");
            test.assertValueEqual(first.plan().getFirst().count(), 1, "Enlarged assignment");
            command("MB-Lead {stop}", 1);
        }
        test.getLevel().removeBlock(other, false);
        var inventory = sessions.body(NOVA).orElseThrow().getInventory();
        inventory.setItem(0, ItemStack.EMPTY);
        command("MB-Mate {mine iron 1}", 1);
        sessions.runner().tick(NOVA);
        test.assertTrue(second.pause().isPresent(), second.status());
        command(team, 1);
        inventory.setItem(0, new ItemStack(Items.IRON_PICKAXE));
        test.assertTrue(second.pause().isEmpty() && second.active().isEmpty(), "Kept an old supply pause");
        command("MB-Mate {resume}", 0);
        command("MB-Lead {stop}", 1);
        command("MB-Mate {follow}", 1);
        var follow = second.active().orElseThrow();
        command("MB-Mate {Mine the iron block I'm pointing at.}", 1);
        command(team, 1);
        test.assertTrue(second.isCurrent(follow) && second.pending().isEmpty() && attempts.getLast().isCancelled(),
                "Pending mining survived or follow was lost");
        command("MB-Mate {Please follow me.}", 1);
        var pending = second.pending().orElseThrow();
        owner.player.setXRot(-85);
        command(team, 0);
        test.assertTrue(first.active().filter(t -> sessions.reservations().owns(t, ore)).isPresent(),
                "Invalid aim withdrew a live mining assignment");
        owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
        command(team, 1);
        test.assertTrue(second.isCurrent(follow) && second.pending().orElseThrow().equals(pending)
                && !attempts.getLast().isCancelled(), "Lost harmless follow");
        command("all {stop}", 1);
    }

    private void exercise(SessionManager sessions, BlockPos camp, BlockPos ore) {
        var lead = sessions.body(MINER).orElseThrow();
        var mate = sessions.body(NOVA).orElseThrow();
        var first = sessions.task(MINER).orElseThrow();
        var second = sessions.task(NOVA).orElseThrow();
        var level = test.getLevel();
        lead.getInventory().setItem(0, new ItemStack(Items.IRON_PICKAXE));
        mate.getInventory().setItem(0, new ItemStack(Items.IRON_PICKAXE));
        lead.getInventory().setItem(1, new ItemStack(Items.COBBLESTONE, 3));
        mate.getInventory().setItem(1, new ItemStack(Items.COBBLESTONE, 3));
        unassigned(sessions, ore);

        var lip = camp.west(2).south(2).below();
        for (int i = 1; i <= 3; i++) level.removeBlock(lip.south(i), false);
        owner.player.snapTo(Vec3.atBottomCenterOf(lip.above()).add(0, 0, -2.25), 0, 36);
        command("MB-Lead {bridge 3}", 1);
        command("MB-Mate {bridge 3}", 1);
        command("MB-Lead {confirm}", 1);
        command("MB-Mate {confirm}", 0);
        test.assertTrue(first.active().isPresent() && second.active().isEmpty(), "Approved span stolen");
        command("all {stop}", 1);
        command("MB-Mate,MB-Lead {bridge 3}", 1);
        test.assertTrue(first.active().isEmpty() && second.outcome().state() == State.AWAIT_CONFIRM,
                "Group bridge must have one named builder");
        command("all {confirm}", 0);
        command("MB-Mate {confirm}", 1);
        owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
        command("MB-Lead,MB-Mate {mine iron 1}", 1);
        test.assertTrue(second.active().isEmpty(), "Unassigned builder kept a confirmed bridge");
        test.assertValueEqual(sessions.reservations().size(), 1, "Bridge site leaked");
        command("MB-Mate {confirm}", 0);
        owner.player.setYRot(0);
        owner.player.setXRot(36);
        command("MB-Mate {bridge 3}", 1);
        test.assertValueEqual(second.outcome().state(), State.AWAIT_CONFIRM, "Missing preview");
        owner.player.setXRot(-85);
        command("MB-Lead,MB-Mate {mine iron 1}", 0);
        test.assertTrue(first.active().filter(t -> sessions.reservations().owns(t, ore)).isPresent()
                && second.outcome().state() == State.AWAIT_CONFIRM, "Invalid team order replaced live tasks");
        command("MB-Mate {confirm}", 1);
        command("all {stop}", 1);
        command("MB-Mate {confirm}", 0);
        for (int i = 1; i <= 3; i++) level.setBlockAndUpdate(lip.south(i), Blocks.STONE.defaultBlockState());

        owner.player.snapTo(Vec3.atBottomCenterOf(camp.west(2)), 0, 0);
        owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
        command("MB-Lead {mine iron 1}", 1);
        var stale = first.active().orElseThrow();
        lead.getInventory().setItem(0, ItemStack.EMPTY);
        sessions.runner().tick(MINER);
        test.assertTrue(first.pause().isPresent(), first.status());
        test.assertValueEqual(sessions.reservations().size(), 0, "Supply pause held the ore");
        command("MB-Mate {mine iron 1}", 1);
        var holder = second.active().orElseThrow();
        lead.getInventory().setItem(0, new ItemStack(Items.IRON_PICKAXE));
        command("MB-Lead {resume}", 0);
        test.assertTrue(sessions.reservations().owns(holder, ore), "Resume stole an occupied cell");
        command("all {stop}", 1);
        command("MB-Lead {mine iron 1}", 1);
        command("MB-Mate {mine iron 1}", 0);
        command("MB-Lead {stop}", 1);
        command("MB-Mate {mine iron 1}", 1);
        var byDimension = new Reservations(t -> t.bot().equals(MINER) ? Level.OVERWORLD : Level.NETHER);
        test.assertTrue(byDimension.claim(stale, ore) && byDimension.claim(holder, ore), "Dimensions collided");
        test.assertFalse(sessions.reservations().claim(stale, ore.west()), "Accepted expired claim");
        sessions.reservations().release(stale);
        test.assertValueEqual(sessions.reservations().size(), 1, "Stale release stole the new claim");
        var collector = second.active().orElseThrow();
        test.startSequence().thenWaitUntil(() -> test.assertTrue(second.outcome().completed() == 1
                        || second.active().isEmpty(), second.status()))
                .thenExecute(() -> {
                    test.assertTrue(sessions.reservations().owns(collector, ore), "Lost pickup claim " + second.outcome());
                    var drops = level.getEntitiesOfClass(ItemEntity.class, new AABB(ore).inflate(1),
                            item -> item.getItem().is(Items.RAW_IRON));
                    test.assertValueEqual(drops.size(), 1, "Fresh raw iron drops");
                    var drop = drops.getFirst();
                    test.assertValueEqual(drop.getItem().getCount(), 1, "Fresh raw iron count");
                    test.assertTrue(drop.hasPickUpDelay() && ((MiningDrops.Carrier) drop).minebot$receipt() != null,
                            "Missing pickup delay or receipt");
                    // Keep this handoff's real drop within reach without changing its spawn or pickup delay.
                    drop.setDeltaMovement(0, drop.getDeltaMovement().y, 0);
                }).thenWaitUntil(() -> test.assertTrue(second.active().isEmpty(), second.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(sessions.reservations().size(), 0, "Pickup claim leaked");
                    test.assertValueEqual(second.outcome().completed(), 1, second.status());
                    test.assertValueEqual(mate.getInventory().countItem(Items.RAW_IRON), 1, "Wrong collector");
                    test.assertValueEqual(lead.getInventory().getItem(0).getDamageValue(), 0, "Cancelled miner dug");
                    mate.snapTo(Vec3.atBottomCenterOf(camp.east(2)), 0, 0);
                    for (int dx = -1; dx <= 2; dx++)
                        level.setBlockAndUpdate(ore.east(dx), Blocks.IRON_ORE.defaultBlockState());
                    level.setBlockAndUpdate(ore.south(), Blocks.DEEPSLATE_IRON_ORE.defaultBlockState());
                }).thenExecuteAfter(4, () -> {
                    owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
                    command("MB-Lead {mine iron 1}", 1);
                    command("MB-Mate {mine iron 1}", 0);
                    // A rejected second order must not discard a prior verified pickup.
                    command("all {stop}", 1);
                    lead.snapTo(Vec3.atBottomCenterOf(camp.north(3)), 0, 0);
                    owner.player.snapTo(Vec3.atBottomCenterOf(camp.east(4)), 0, 0);
                    command("MB-Mate {deliver}", 1);
                    owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore.east(2)));
                    command("MB-Lead,MB-Mate {mine iron 1}", 1);
                    test.assertTrue(second.active().isEmpty(), "Unassigned courier kept tossing");
                    command("MB-Mate {deliver}", 1);
                    command("all {stop}", 1);
                    lead.snapTo(Vec3.atBottomCenterOf(camp), 0, 0);
                    owner.player.snapTo(Vec3.atBottomCenterOf(camp.west(2)), 0, 0);
                }).thenExecuteAfter(4, () -> {
                    owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
                    command("MB-Lead,MB-Mate {mine iron 3}", 1);
                    test.assertValueEqual(first.plan().getFirst().count(), 2, "Lead share");
                    test.assertValueEqual(second.plan().getFirst().count(), 1, "Mate share");
                }).thenWaitUntil(() -> test.assertTrue(first.active().isEmpty() && second.active().isEmpty(),
                        first.status() + ", " + second.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(first.outcome().completed(), 2, first.status());
                    test.assertValueEqual(second.outcome().completed(), 1, second.status());
                    test.assertValueEqual(lead.getInventory().countItem(Items.RAW_IRON)
                            + mate.getInventory().countItem(Items.RAW_IRON), 4, "Team drops");
                    test.assertTrue(level.getBlockState(ore.east(2)).is(Blocks.IRON_ORE)
                            && level.getBlockState(ore.south()).is(Blocks.DEEPSLATE_IRON_ORE), "Exceeded team quota");
                    test.assertValueEqual(sessions.reservations().size(), 0, "Group claims leaked");
                    level.removeBlock(ore.east(2), false);
                    level.removeBlock(ore.south(), false);
                    resumeBesideMate(sessions, camp, ore);
                });
    }

    private void resumeBesideMate(SessionManager sessions, BlockPos camp, BlockPos ore) {
        var lead = sessions.body(MINER).orElseThrow();
        var mate = sessions.body(NOVA).orElseThrow();
        var first = sessions.task(MINER).orElseThrow();
        var second = sessions.task(NOVA).orElseThrow();
        var level = test.getLevel();
        lead.getInventory().clearContent();
        mate.getInventory().clearContent();
        lead.getInventory().setItem(12, new ItemStack(Items.RAW_IRON, 5));
        mate.getInventory().setItem(12, new ItemStack(Items.RAW_IRON, 6));
        mate.getInventory().setItem(0, new ItemStack(Items.IRON_PICKAXE));
        // Four blocks away is within mining reach but beyond pickup range when the delay expires.
        lead.snapTo(Vec3.atBottomCenterOf(camp.north()), 0, 0);
        mate.snapTo(Vec3.atBottomCenterOf(camp.east(2)), 0, 0);
        for (int dx = -1; dx <= 1; dx++) level.setBlockAndUpdate(ore.east(dx), Blocks.IRON_ORE.defaultBlockState());
        var sequence = test.startSequence().thenExecuteAfter(5, () -> {
            owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
            command("MB-Lead,MB-Mate {mine iron 3}", 1);
        }).thenWaitUntil(() -> test.assertTrue(first.pause().isPresent() && second.active().isEmpty(),
                first.status() + " " + second.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(mate.getInventory().countItem(Items.RAW_IRON), 7, "Mate's own pickup");
                    lead.getInventory().setItem(0, new ItemStack(Items.IRON_PICKAXE));
                    command("MB-Lead {resume}", 1);
                }).thenWaitUntil(() -> test.assertValueEqual(first.outcome().completed(), 1, first.status()))
                .thenExecute(() -> {
                    // Keep one actual drop within natural reach of both actors, without changing pickup delay.
                    var drop = level.getEntitiesOfClass(ItemEntity.class, new AABB(ore).inflate(1)).getFirst();
                    test.assertTrue(((MiningDrops.Carrier) drop).minebot$receipt() != null, "Unattributed drop");
                    drop.setPos(Vec3.atBottomCenterOf(ore).add(0.47, 0.12, 0));
                    drop.setDeltaMovement(Vec3.ZERO);
                }).thenWaitUntil(() -> test.assertTrue(first.active().isEmpty(), first.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(first.outcome().completed(), 2, first.status());
                    test.assertValueEqual(lead.getInventory().countItem(Items.RAW_IRON), 7, "Resumed miner's pickups");
                    test.assertValueEqual(mate.getInventory().countItem(Items.RAW_IRON), 7, "Mate stole another pickup");
                    lead.snapTo(Vec3.atBottomCenterOf(camp.west(3)), 0, 0);
                    mate.snapTo(Vec3.atBottomCenterOf(camp.east(3)), 0, 0);
                    owner.player.snapTo(Vec3.atBottomCenterOf(camp), 0, 0);
                }).thenExecuteAfter(5, () -> command("all {deliver}", 1))
                .thenExecuteAfter(2, () -> {
                    test.assertValueEqual(first.outcome().completed(), 2, "Lead's verified throw");
                    test.assertValueEqual(second.outcome().completed(), 1, "Mate's verified throw");
                    test.assertValueEqual(lead.getInventory().countItem(Items.RAW_IRON), 5, "Lead stock");
                    test.assertValueEqual(mate.getInventory().countItem(Items.RAW_IRON), 6, "Mate stock");
                    command("all {deliver}", 0);
                    int thrown = level.getEntitiesOfClass(ItemEntity.class, new AABB(camp).inflate(5)).stream()
                            .filter(item -> item.getItem().is(Items.RAW_IRON)).mapToInt(item -> item.getItem().getCount()).sum();
                    test.assertValueEqual(thrown, 3, "Wrong quantity tossed");
                });
        sequence.thenWaitUntil(() -> {
            // Embedded viewers have no network tick. Run vanilla collection, with its pickup delay.
            owner.player.doTick();
            test.assertValueEqual(owner.player.getInventory().countItem(Items.RAW_IRON), 3, "Two genuine deliveries");
        });
        for (boolean human : List.of(true, false)) {
            sequence.thenExecute(() -> {
                lead.snapTo(Vec3.atBottomCenterOf(camp.north()), 0, 0);
                mate.snapTo(Vec3.atBottomCenterOf(camp.east(2)), 0, 0);
                owner.player.snapTo(Vec3.atBottomCenterOf(camp.west(2)), 0, 0);
                level.setBlockAndUpdate(ore, Blocks.IRON_ORE.defaultBlockState());
            }).thenExecuteAfter(4, () -> {
                owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
                command("MB-Lead {mine iron 1}", 1);
            }).thenWaitUntil(() -> test.assertValueEqual(first.outcome().completed(), 1, first.status()))
                    .thenExecute(() -> {
                        if (!human) command("MB-Lead {stop}", 1);
                        var recipient = human ? owner.player : mate;
                        recipient.snapTo(Vec3.atBottomCenterOf(ore), 0, 0);
                    }).thenWaitUntil(() -> {
                        if (human) owner.player.doTick();
                        var recipient = human ? owner.player : mate;
                        test.assertValueEqual(recipient.getInventory().countItem(Items.RAW_IRON), human ? 4 : 7,
                                human ? "Player blocked by an active claim" : "Stopped claim prevented pickup");
                    }).thenExecute(() -> {
                        if (human) test.assertTrue(first.active().isPresent(), "Player only collected after retirement");
                        command("all {stop}", 1);
                        test.assertValueEqual(lead.getInventory().countItem(Items.RAW_IRON), 5, "Unverified pickup");
                        command("all {deliver}", 0);
                    });
        }
        sequence.thenExecuteAfter(4, () -> sameDirection(sessions, camp));
    }

    private void sameDirection(SessionManager sessions, BlockPos camp) {
        var lead = sessions.body(MINER).orElseThrow();
        var mate = sessions.body(NOVA).orElseThrow();
        var first = sessions.task(MINER).orElseThrow();
        var second = sessions.task(NOVA).orElseThrow();
        var level = test.getLevel();
        test.startSequence().thenExecute(() -> {
                    lead.snapTo(Vec3.atBottomCenterOf(camp), 0, 0);
                    mate.snapTo(Vec3.atBottomCenterOf(camp.east(2)), 0, 0);
                    owner.player.snapTo(Vec3.atBottomCenterOf(camp.south(12)), 180, 0);
                    for (int dx = -6; dx <= 6; dx++) {
                        if (dx == 0) continue;
                        for (int z = 2; z <= 8; z++) {
                            if (z != 4 && Math.abs(dx) != 1) continue;
                            for (int dy = 0; dy < 3; dy++)
                                level.setBlockAndUpdate(camp.offset(dx, dy, z), Blocks.STONE.defaultBlockState());
                        }
                    }
                    sessions.watch().forget(MINER);
                    sessions.watch().forget(NOVA);
                }).thenExecuteAfter(3, () -> {
                    command("all {follow}", 1);
                    var target = camp.south(11);
                    var mine = first.active().orElseThrow();
                    var other = second.active().orElseThrow();
                    var claims = sessions.reservations();
                    var origin = lead.position();
                    test.assertTrue(claims.enter(other, List.of(target)), "Reserve passage");
                    test.assertFalse(sessions.guard().catchUp(mine, lead, owner.player, target), "Occupied passage");
                    claims.leavePassage(other);
                    test.assertTrue(claims.step(other, target), "Reserve step");
                    test.assertFalse(sessions.guard().catchUp(mine, lead, owner.player, target), "Occupied step");
                    test.assertValueEqual(lead.position(), origin, "Moved despite reservation");
                    claims.release(other);
                    test.assertTrue(sessions.guard().catchUp(mine, lead, owner.player, target), "Released landing");
                    test.assertValueEqual(lead.position(), Vec3.atBottomCenterOf(target), "Wrong landing");
                    test.assertFalse(claims.step(other, target), "Lost landing claim in the same tick");
                    // Restore both contenders and the original step reservation for the runner check.
                    lead.snapTo(origin, 0, 0);
                    claims.release(mine);
                    test.assertTrue(claims.step(other, target), "Restore step");
                    sessions.runner().tick(MINER);
                    sessions.runner().tick(NOVA);
                    test.assertTrue(lead.distanceToSqr(owner.player) <= 16 && mate.distanceToSqr(owner.player) <= 16
                            && !lead.getBoundingBox().intersects(mate.getBoundingBox()), "Shared catch-up landing");
                    // Reset to the mouths and actually walk the full passage.
                    command("all {stop}", 1);
                    lead.snapTo(Vec3.atBottomCenterOf(camp), 0, 0);
                    mate.snapTo(Vec3.atBottomCenterOf(camp.east(2)), 0, 0);
                    sessions.watch().forget(MINER);
                    sessions.watch().forget(NOVA);
                    command("all {retreat}", 1);
                })
                .thenWaitUntil(() -> test.assertTrue(lead.distanceToSqr(owner.player) <= 16
                        && mate.distanceToSqr(owner.player) <= 16,
                        "Narrow passage " + first.status() + lead.position() + second.status() + mate.position()))
                .thenExecute(() -> {
                    command("all {stop}", 1);
                    lead.snapTo(Vec3.atBottomCenterOf(camp), 0, 0);
                    mate.snapTo(Vec3.atBottomCenterOf(camp.south(10)), 180, 0);
                    owner.player.snapTo(Vec3.atBottomCenterOf(camp.west(4)), 0, 0);
                }).thenExecuteAfter(4, () -> opposite(sessions, camp));
    }

    private void opposite(SessionManager sessions, BlockPos camp) {
        // The same guarded walk used to reach two fixed work stances, starting at opposite mouths.
        var paths = new FollowTask[] {
                new FollowTask(sessions), new FollowTask(sessions) };
        var actors = List.of(MINER, NOVA);
        var goals = List.of(camp.south(12).east(2), camp.north().west(2));
        var tickets = actors.stream().map(id -> {
            var slot = sessions.task(id).orElseThrow();
            var ticket = slot.begin(UUID.randomUUID());
            test.assertTrue(slot.accept(ticket, List.of(new Step("return", "owner", 0))), "Walk");
            return ticket;
        }).toList();
        var failed = new boolean[1];
        test.startSequence().thenWaitUntil(() -> {
            int done = 0;
            for (int i = 0; i < 2; i++) {
                var result = paths[i].walkTo(tickets.get(i), owner.player, goals.get(i));
                if (result.state() == State.BLOCKED) failed[0] = true;
                if (result.state() == State.DONE) done++;
            }
            var a = sessions.body(MINER).orElseThrow().blockPosition().getZ() - camp.getZ();
            var b = sessions.body(NOVA).orElseThrow().blockPosition().getZ() - camp.getZ();
            if (a >= 2 && a <= 8 && b >= 2 && b <= 8) failed[0] = true;
            if (!failed[0]) test.assertValueEqual(done, 2, "Opposing traffic");
        }).thenExecute(() -> {
            test.assertFalse(failed[0], "Opposing traffic deadlocked or entered together");
            command("all {stop}", 1);
        }).thenSucceed();
    }

    @GameTest(environment = "minebot-gametest:passage", maxTicks = 440)
    public void clearExitForOppositeOwner(GameTestHelper test) throws ReflectiveOperationException {
        this.test = test;
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        var corner = test.absolutePos(new BlockPos(0, 92, 0)).immutable();
        var level = test.getLevel();
        for (int x = 0; x <= 15; x++) {
            for (int z = 0; z <= 15; z++) {
                level.setBlockAndUpdate(corner.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                if (z == 7 && x != 8 || (x == 7 || x == 9) && z >= 4 && z <= 10)
                    for (int y = 0; y < 3; y++)
                        level.setBlockAndUpdate(corner.offset(x, y, z), Blocks.STONE.defaultBlockState());
            }
        }
        owner = new Viewer(test, corner.offset(5, 0, 1), "NorthOwner");
        var south = new Viewer(test, corner.offset(10, 0, 14), "SouthOwner");
        south.player.setYRot(180);
        var a = owner.player.getUUID();
        var b = south.player.getUUID();
        var northbound = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000223"));
        var southbound = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000224"));
        var world = server.getWorldPath(LevelResource.ROOT);
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var dir = Files.createDirectory(world.resolve("passage"));
                var name = world.toAbsolutePath().normalize().getFileName();
                var config = Files.writeString(dir.resolve("bots.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000223","name":"MB-North",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}},
                         {"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000224","name":"MB-South",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(name, northbound.value(), a, corner.getX() + 8, corner.getY(), corner.getZ() + 12,
                                name, southbound.value(), b, corner.getX() + 8, corner.getY(), corner.getZ() + 2));
                return SessionFixture.prepareSession(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        var minimum = new double[]{100};
        owner.fixture.whenActive(test, loaded, sessions ->
                owner.fixture.loadCourse(test, corner, corner.offset(15, 0, 15))
                        .thenExecuteAfter(1, () -> owner.fixture.joinActive(northbound))
                        .thenWaitUntil(() -> test.assertTrue(sessions.body(northbound).isPresent(), "Joining northbound"))
                        .thenExecute(() -> owner.fixture.joinActive(b, southbound))
                        .thenWaitUntil(() -> test.assertTrue(sessions.body(southbound).isPresent(), "Joining southbound"))
                        .thenExecuteAfter(3, () -> {
                            sessions.body(northbound).orElseThrow().setYRot(180);
                            test.assertValueEqual(MineBotCommand.dispatch(south.player, "command retreat MB-South"), 1, south.message);
                            command("MB-North {retreat}", 1);
                        }).thenWaitUntil(() -> {
                            var first = sessions.body(northbound).orElseThrow();
                            var second = sessions.body(southbound).orElseThrow();
                            minimum[0] = Math.min(minimum[0], first.distanceToSqr(second));
                            test.assertTrue(first.distanceToSqr(owner.player) < 16 && second.distanceToSqr(south.player) < 16,
                                    "Blocked exit " + first.position() + " " + second.position());
                        }).thenExecute(() -> {
                            test.assertTrue(minimum[0] > 0.53 * 0.53, "Bodies collided");
                            command("MB-North {stop}", 1);
                            test.assertValueEqual(MineBotCommand.dispatch(south.player, "command stop MB-South"), 1, south.message);
                        }).thenExecuteAfter(10, () -> {
                            // This time the obstruction is deliberate. A partial route down the wrong side
                            // of the wall must not reset the progress deadline on each trip back.
                            var first = sessions.body(northbound).orElseThrow();
                            var second = sessions.body(southbound).orElseThrow();
                            first.snapTo(Vec3.atBottomCenterOf(corner.offset(8, 0, 3)).add(0, 0, -0.5), 180, 0);
                            second.snapTo(Vec3.atBottomCenterOf(corner.offset(9, 0, 3)), 0, 0);
                            command("MB-North {wait}", 1);
                            south.literals.clear();
                        }).thenExecuteAfter(4, () ->
                                test.assertValueEqual(MineBotCommand.dispatch(south.player, "command retreat MB-South"), 1, south.message))
                        .thenWaitUntil(() -> test.assertValueEqual(sessions.task(southbound).orElseThrow().outcome().state(),
                                State.BLOCKED, "Repeated partial path did not time out"))
                        .thenExecute(() -> {
                            var stationary = Vec3.atBottomCenterOf(corner.offset(8, 0, 3)).add(0, 0, -0.5);
                            test.assertTrue(sessions.body(northbound).orElseThrow().position().distanceToSqr(stationary)
                                    < 0.001, "Moved an explicitly waiting actor");
                            test.assertTrue(south.literals.stream().anyMatch(line -> line.contains("No safe route")),
                                    "Missing private obstruction report");
                        }).thenSucceed());
    }
}
