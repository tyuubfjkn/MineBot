package dev.minebot;

import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.MineBotCommand;
import dev.minebot.command.CommandAccess;
import dev.minebot.skill.MiningDrops;
import dev.minebot.task.Outcome;
import dev.minebot.task.TaskSlot;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class DeliveryTest {
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000111"));

    @GameTest(environment = "minebot-gametest:delivery", maxTicks = 1200)
    public void deliverOnlyOnce(GameTestHelper test) throws ReflectiveOperationException {
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        for (int x = 0; x <= 4; x++)
            for (int z = 0; z <= 4; z++) test.setBlock(x, 0, z, Blocks.STONE);
        var feet = test.absolutePos(new BlockPos(0, 1, 0)).immutable();
        var camp = feet.east(2);
        var owner = new OverheadTest.Viewer(test, feet, "Courier");
        var other = new OverheadTest.Viewer(test, feet.east(4), "Bystander");
        var ownerId = owner.player.getUUID();
        var world = server.getWorldPath(LevelResource.ROOT);
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var dir = Files.createDirectory(world.resolve("delivery-test"));
                var name = world.toAbsolutePath().normalize().getFileName();
                var config = Files.writeString(dir.resolve("bots.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000111","name":"MB-Give",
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
            other.player.snapTo(Vec3.atBottomCenterOf(camp), 0, 0);
            owner.fixture.joinActive(ID);
            test.startSequence().thenWaitUntil(() -> test.assertValueEqual(manager.state(ID),
                            SessionManager.State.OFFLINE, "Reject occupied camp"))
                    .thenExecute(() -> {
                        test.assertTrue(owner.message.contains("occupied") && owner.message.contains("registered"),
                                "Missing occupied-camp diagnostic " + owner.message);
                        test.assertValueEqual(manager.registry().roster(ownerId), List.of(ID), "Repeated registration");
                        other.player.snapTo(Vec3.atBottomCenterOf(feet.east(4)), 0, 0);
                        owner.fixture.joinActive(ID);
                    }).thenWaitUntil(() -> test.assertTrue(manager.body(ID).isPresent(), "Joining"))
                    .thenExecuteAfter(3, () -> exercise(test, manager, owner, other, feet));
        });
    }

    private static void exercise(GameTestHelper test, SessionManager manager, OverheadTest.Viewer owner,
                                 OverheadTest.Viewer other, BlockPos feet) {
        var root = feet.offset(2, 0, 3);
        var level = test.getLevel();
        // Exercise real pickups, partial transfers and replay without randomly launching a drop
        // beyond the pickup box. MineIronTest covers unmodified vanilla trajectories.
        var seam = new AABB(root).inflate(1, 0, 0);
        test.onEachTick(() -> {
            for (var drop : level.getEntitiesOfClass(ItemEntity.class, seam)) {
                if (drop.tickCount <= 1 && ((MiningDrops.Carrier) drop).minebot$receipt() != null)
                    drop.setDeltaMovement(0, drop.getDeltaMovement().y, 0);
            }
        });

        var bot = manager.body(ID).orElseThrow();
        var slot = manager.task(ID).orElseThrow();
        var attempts = DelayedPlanTest.enroll(owner);
        var inventory = bot.getInventory();
        inventory.setSelectedItem(new ItemStack(Items.IRON_PICKAXE));
        inventory.setItem(5, new ItemStack(Items.RAW_IRON, 5));
        level.setBlockAndUpdate(root, Blocks.IRON_ORE.defaultBlockState());
        level.setBlockAndUpdate(root.west(), Blocks.IRON_ORE.defaultBlockState());
        owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(root));
        test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command mine MB-Give iron 2"), 1, owner.message);
        var seq = test.startSequence();
        seq.thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(inventory.countItem(Items.RAW_IRON), 7, "Actual ore pickups");
                    var pickup = bot.position();
                    bot.snapTo(Vec3.atBottomCenterOf(feet.east(4).south(4)), 0, 0);
                    bot.setOnGround(true);
                    test.assertTrue(bot.distanceToSqr(owner.player) > 12.25, "Expected a distant issuer");
                    test.assertValueEqual(DelayedPlanTest.ticketOrFixed(owner,
                            "MB-Give {Come back and give me the drops.}"), 1, owner.message);
                    var ticket = slot.pending().orElseThrow();
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command mine MB-Give iron 99"), 0, "Bad syntax");
                    test.assertValueEqual(MineBotCommand.dispatch(other.player, "command bridge MB-Give 2"), 0, "Wrong owner");
                    test.assertValueEqual(slot.pending().orElseThrow(), ticket, "Invalid order cancelled delivery");
                    owner.player.setXRot(-85);
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command mine MB-Give iron 1"), 0, "No ore");
                    test.assertTrue(slot.pending().filter(ticket::equals).isPresent() && !attempts.getLast().isDone(),
                            "Invalid aim displaced a pending delivery");
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command stop MB-Give"), 1, owner.message);
                    test.assertTrue(slot.pending().isEmpty() && attempts.getLast().isCancelled(),
                            "Stop retained an unsafe delivery " + owner.message);
                    test.assertValueEqual(DelayedPlanTest.ticketOrFixed(owner,
                            "MB-Give {Come back and give me the drops.}"), 1, owner.message);
                    attempts.getLast().complete("""
                            {"plans":{"b1":[{"action":"return_to_owner","target":"owner","count":0},
                            {"action":"deliver","target":"owner","count":0}]}}""");
                    manager.requests().tick();
                    test.assertValueEqual(slot.plan().size(), 2, "Couldn't return for handoff");
                    test.assertValueEqual(DelayedPlanTest.ticketOrFixed(owner,
                            "MB-Give {Build a one-block bridge.}"), 0, "No edge");
                    test.assertTrue(slot.active().isEmpty() && owner.message.contains("stopped"), owner.message);
                    bot.snapTo(pickup, 0, 0);
                    bot.setOnGround(true);
                    var gift = new ItemEntity(level, bot.getX(), bot.getY(), bot.getZ(),
                            new ItemStack(Items.RAW_IRON, 4));
                    level.addFreshEntity(gift);
                }).thenWaitUntil(() -> test.assertValueEqual(inventory.countItem(Items.RAW_IRON), 11, "Gift"))
                .thenExecute(() -> {
                    owner.player.snapTo(Vec3.atBottomCenterOf(root.west().north(3)), 0, 0);
                    test.assertValueEqual(MineBotCommand.dispatch(other.player, "command deliver MB-Give"), 0, "Wrong owner");
                    level.setBlockAndUpdate(root.west().north(), Blocks.STONE.defaultBlockState());
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command deliver MB-Give"), 0, "Through wall");
                    level.removeBlock(root.west().north(), false);
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command deliver MB-Give"), 1, owner.message);
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command stop MB-Give"), 1, "Stop");
                }).thenExecuteAfter(2, () -> {
                    test.assertValueEqual(inventory.countItem(Items.RAW_IRON), 11, "Tossed after stop");
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command deliver MB-Give"), 1, owner.message);
                    other.player.snapTo(Vec3.atBottomCenterOf(root.west().north()), 0, 0);
                }).thenExecuteAfter(2, () -> {
                    test.assertValueEqual(inventory.countItem(Items.RAW_IRON), 11, "Player crossed during handoff");
                    other.player.snapTo(Vec3.atBottomCenterOf(feet.east(4)), 0, 0);
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command retreat MB-Give"), 1, owner.message);
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command deliver MB-Give"), 1, owner.message);
                }).thenExecuteAfter(2, () -> {
                    test.assertValueEqual(inventory.countItem(Items.RAW_IRON), 9, "Old stock and gift");
                    int tossed = level.getEntitiesOfClass(ItemEntity.class, new AABB(root).inflate(3))
                            .stream().mapToInt(item -> item.getItem().getCount()).sum();
                    test.assertValueEqual(tossed, 2, slot.status());
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command deliver MB-Give"), 0, "Replay");
                    test.assertValueEqual(DelayedPlanTest.ticketOrFixed(owner,
                            "MB-Give {Give me the drops.}"), 0, "Paid replay");
                    test.assertValueEqual(attempts.size(), 2, "Submitted rejected handoff");
                }).thenExecuteAfter(2, () ->
                        test.assertValueEqual(inventory.countItem(Items.RAW_IRON), 9, "Tossed on replay"));
        nextTrip(test, seq, manager, owner, root, attempts);
        resupply(test, seq, owner, bot, slot, root, "MB-Give");
        resupply(test, seq, owner, bot, slot, root, "all");
        tight(test, seq, owner, bot, slot, root);
        partial(test, seq, owner, bot, slot, root);
        mixed(test, seq, owner, bot, slot, root);
        transition(test, seq, manager, owner, other, bot, slot, root);
        seq.thenSucceed();
    }

    private static void nextTrip(GameTestHelper test, GameTestSequence seq, SessionManager manager,
                                 OverheadTest.Viewer owner, BlockPos root, List<CompletableFuture<String>> attempts) {
        var bot = manager.body(ID).orElseThrow();
        var slot = manager.task(ID).orElseThrow();
        var inventory = bot.getInventory();
        var next = root.west();
        String order = "MB-Give {Come back to me, then mine the iron block I'm pointing at.}";
        seq.thenExecute(() -> {
            prepare(owner, bot, root);
            inventory.setSelectedItem(new ItemStack(Items.IRON_PICKAXE));
            inventory.setItem(5, new ItemStack(Items.RAW_IRON, 5));
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command mine MB-Give iron 1"), 1, owner.message);
        }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(inventory.countItem(Items.RAW_IRON), 6, "First trip pickup");
                    bot.level().setBlockAndUpdate(next, Blocks.IRON_ORE.defaultBlockState());
                    bot.snapTo(Vec3.atBottomCenterOf(next.north(3)), 0, 0);
                    bot.setOnGround(true);
                    owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(next));
                    for (var reply : List.of("{\"plans\":{}}", """
                            {"plans":{"b1":[{"action":"clarify","target":"self","count":0}]}}""")) {
                        test.assertValueEqual(DelayedPlanTest.ticketOrFixed(owner, order), 1, owner.message);
                        attempts.getLast().complete(reply);
                        manager.requests().tick();
                        test.assertTrue(slot.pending().isEmpty() && slot.active().isEmpty(), slot.status());
                        test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command deliver MB-Give"), 1, owner.message);
                        test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command stop MB-Give"), 1, owner.message);
                    }
                    bot.snapTo(Vec3.atBottomCenterOf(root.east(2).south()), 0, 0);
                    bot.setOnGround(true);
                    test.assertTrue(bot.distanceToSqr(owner.player) > 12.25, "Already home");
                    test.assertValueEqual(DelayedPlanTest.ticketOrFixed(owner, order), 1, owner.message);
                    attempts.getLast().complete("""
                            {"plans":{"b1":[{"action":"return_to_owner","target":"owner","count":0},
                            {"action":"mine_iron","target":"pointed","count":1}]}}""");
                    manager.requests().tick();
                    test.assertValueEqual(slot.plan().size(), 2, slot.status());
                    test.assertValueEqual(slot.plan().getFirst().action(), "return_to_owner", slot.status());
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command stop MB-Give"), 1, owner.message);
                    owner.player.snapTo(Vec3.atBottomCenterOf(root.east(2)), 0, 0);
                }).thenExecuteAfter(3, () -> {
                    test.assertTrue(manager.guard().allowHandoff(ID, null), "Handoff obstructed");
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command deliver MB-Give"), 0, owner.message);
                    test.assertTrue(owner.message.contains("No verified mining drops"), owner.message);
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command deliver MB-Give"), 0, "Replay");
                }).thenExecuteAfter(2, () -> {
                    test.assertValueEqual(inventory.countItem(Items.RAW_IRON), 6, "Tossed a previous trip's drops");
                    test.assertTrue(bot.level().getBlockState(next).is(Blocks.IRON_ORE), "Mined after stop");
                    test.assertTrue(bot.level().getEntitiesOfClass(ItemEntity.class, new AABB(root).inflate(5)).isEmpty(),
                            "Unexpected drop");
                });
    }

    private static void prepare(OverheadTest.Viewer owner, ServerPlayer bot, BlockPos root) {
        var level = bot.level();
        level.getEntitiesOfClass(ItemEntity.class, new AABB(root).inflate(5)).forEach(ItemEntity::discard);
        bot.getInventory().clearContent();
        bot.getInventory().setSelectedSlot(0);
        bot.snapTo(Vec3.atBottomCenterOf(root.north(3)), 0, 0);
        bot.setOnGround(true);
        owner.player.snapTo(Vec3.atBottomCenterOf(root.north(3).west(2)), 0, 0);
        owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(root));
        level.setBlockAndUpdate(root, Blocks.IRON_ORE.defaultBlockState());
    }

    private static void resupply(GameTestHelper test, GameTestSequence seq, OverheadTest.Viewer owner,
                                 ServerPlayer bot, TaskSlot slot, BlockPos root, String selector) {
        var inv = bot.getInventory();
        seq.thenExecute(() -> {
            prepare(owner, bot, root);
            var pick = new ItemStack(Items.IRON_PICKAXE);
            pick.setDamageValue(pick.getMaxDamage() - 1);
            inv.setSelectedItem(pick);
            bot.level().setBlockAndUpdate(root.west(), Blocks.DEEPSLATE_IRON_ORE.defaultBlockState());
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command mine MB-Give iron 2"), 1, owner.message);
        }).thenWaitUntil(() -> test.assertTrue(slot.pause().isPresent(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(inv.countItem(Items.RAW_IRON), 1, "First pick broke");
                    var pick = new ItemStack(Items.IRON_PICKAXE);
                    pick.enchant(bot.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
                            .getOrThrow(Enchantments.SILK_TOUCH), 1);
                    inv.setItem(15, pick);
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Give"), 1, owner.message);
                }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(inv.countItem(Items.DEEPSLATE_IRON_ORE), 1, "Silk pickup");
                    owner.player.snapTo(Vec3.atBottomCenterOf(root.west().north(3)), 0, 0);
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command deliver MB-Give"), 1, owner.message);
                }).thenWaitUntil(() -> test.assertValueEqual(slot.outcome().completed(), 1, slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command stop " + selector), 1, "Stop");
                    test.assertTrue(owner.message.contains("MB-Give") && owner.message.contains("Tossed 1 item"),
                            owner.message);
                })
                .thenExecuteAfter(2, () -> {
                    test.assertValueEqual(inv.countItem(Items.RAW_IRON) + inv.countItem(Items.DEEPSLATE_IRON_ORE),
                            1, "Second throw after stop");
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command deliver MB-Give"), 1, owner.message);
                    test.assertTrue(owner.message.contains("1 item."), owner.message);
                }).thenExecuteAfter(2, () -> {
                    test.assertValueEqual(slot.outcome().completed(), 1, slot.status());
                    test.assertTrue(slot.status().contains("1 item."), slot.status());
                    test.assertValueEqual(inv.countItem(Items.RAW_IRON), 0, "Old ticket lost");
                    test.assertValueEqual(inv.countItem(Items.DEEPSLATE_IRON_ORE), 0, "New ticket lost");
                });
    }

    private static void tight(GameTestHelper test, GameTestSequence seq, OverheadTest.Viewer owner,
                              ServerPlayer bot, TaskSlot slot, BlockPos root) {
        var inv = bot.getInventory();
        seq.thenExecute(() -> {
            prepare(owner, bot, root);
            inv.setSelectedItem(new ItemStack(Items.IRON_PICKAXE));
            inv.setItem(1, new ItemStack(Items.RAW_IRON, 61));
            for (int i = 2; i < inv.getNonEquipmentItems().size(); i++)
                inv.setItem(i, new ItemStack(Items.DIRT, 64));
            bot.level().setBlockAndUpdate(root.west(), Blocks.IRON_ORE.defaultBlockState());
            bot.level().setBlockAndUpdate(root.east(), Blocks.IRON_ORE.defaultBlockState());
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command mine MB-Give iron 3"), 1, owner.message);
        }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(slot.outcome().state(), Outcome.State.DONE, slot.status());
                    test.assertValueEqual(inv.countItem(Items.RAW_IRON), 64, "Double-counted reservations");
                });
    }

    private static void partial(GameTestHelper test, GameTestSequence seq, OverheadTest.Viewer owner,
                                ServerPlayer bot, TaskSlot slot, BlockPos root) {
        var level = bot.level();
        var inv = bot.getInventory();
        var area = new AABB(root).inflate(3);
        seq.thenExecute(() -> {
            prepare(owner, bot, root);
            var pick = new ItemStack(Items.IRON_PICKAXE);
            pick.enchant(bot.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
                    .getOrThrow(Enchantments.FORTUNE), 3);
            inv.setSelectedItem(pick);
            inv.setItem(1, new ItemStack(Items.RAW_IRON, 56));
            for (int i = 2; i < inv.getNonEquipmentItems().size(); i++)
                inv.setItem(i, new ItemStack(Items.DIRT, 64));
            level.setBlockAndUpdate(root.west(), Blocks.IRON_ORE.defaultBlockState());
            // Pin only the vanilla iron-ore loot sequence in this disposable world to rolls of 1 and 2.
            GameTestApi.randomSequence(level, Identifier.withDefaultNamespace("blocks/iron_ore")).setSeed(17);
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command mine MB-Give iron 2"), 1, owner.message);
        }).thenWaitUntil(() -> test.assertTrue(level.getBlockState(root.west()).isAir(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(inv.countItem(Items.RAW_IRON), 57, "First Fortune pickup");
                    var drop = level.getEntitiesOfClass(ItemEntity.class, area).getFirst();
                    test.assertValueEqual(drop.getItem().getCount(), 2, "Second Fortune roll");
                    var gift = new ItemEntity(level, bot.getX(), bot.getY(), bot.getZ(),
                            new ItemStack(Items.RAW_IRON, 6));
                    gift.setTarget(bot.getUUID());
                    level.addFreshEntity(gift);
                }).thenWaitUntil(() -> test.assertValueEqual(inv.countItem(Items.RAW_IRON), 63, "Separate gift"))
                .thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecuteAfter(5, () -> {
                    test.assertValueEqual(inv.countItem(Items.RAW_IRON), 64, "One partial pickup");
                    var rest = level.getEntitiesOfClass(ItemEntity.class, area).getFirst();
                    test.assertValueEqual(rest.getItem().getCount(), 1, "Uncollected remainder");
                    // Keep it apart from the new throw and avoid another pickup once space opens.
                    rest.setNeverPickUp();
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command deliver MB-Give"), 1, owner.message);
                }).thenExecuteAfter(3, () -> {
                    test.assertValueEqual(slot.outcome().completed(), 2, "Partial pickup or repeated contact miscounted");
                    test.assertValueEqual(inv.countItem(Items.RAW_IRON), 62, "Spent old stock or gift");
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command deliver MB-Give"), 0, "Repeat handoff");
                });
    }

    private static void transition(GameTestHelper test, GameTestSequence seq, SessionManager manager,
                                   OverheadTest.Viewer owner, OverheadTest.Viewer visitor,
                                   ServerPlayer bot, TaskSlot slot, BlockPos root) {
        seq.thenExecute(() -> {
            prepare(owner, bot, root);
            bot.getInventory().setSelectedItem(new ItemStack(Items.IRON_PICKAXE));
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command mine MB-Give iron 1"), 1, owner.message);
        }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecute(() -> {
                    owner.player.snapTo(Vec3.atBottomCenterOf(root.north(3).west()), 0, 0);
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command deliver MB-Give"), 1, owner.message);
                    owner.fixture.defer(() -> {
                        var player = owner.player.connection.player;
                        if (player != owner.player && player.level().getServer().getPlayerList().getPlayer(player.getUUID()) == player)
                            player.connection.onDisconnect(new DisconnectionDetails(Component.literal("Test logout")));
                    });
                    test.assertValueEqual(visitor.labels.size(), 1, "Missing visitor label before death");
                    visitor.watched = visitor.labels.iterator().next();
                    die(test, owner.player);
                    test.assertFalse(CommandAccess.eligible(owner.player), "Dead owner retained command access");
                    test.assertTrue(manager.task(ID).isEmpty() && slot.active().isEmpty(), "Delivery still executable");
                }).thenExecuteAfter(25, () -> {
                    test.assertValueEqual(bot.getInventory().countItem(Items.RAW_IRON), 1, "Toss after owner transition");
                    test.assertTrue(manager.isOnlineBody(bot), "Lost companion on death screen");
                    test.assertTrue(manager.body(ID).isEmpty() && manager.task(ID).isEmpty()
                            && manager.owner(ID).isEmpty(), "Death screen allowed control");
                    test.assertTrue(owner.labels.isEmpty(), "Dead owner still received a label");
                    test.assertValueEqual(visitor.labels, Set.of(visitor.watched),
                            "Lost visitor label during owner death");
                    test.assertTrue(visitor.text.startsWith("MB-Give\nHP ") && visitor.text.endsWith("\nStopped"),
                            "Stale visitor label during owner death: " + visitor.text);
                    bot.setInvisible(true);
                    manager.updateDisplays();
                    test.assertTrue(visitor.labels.isEmpty(), "Invisible companion exposed during owner death");
                    bot.setInvisible(false);
                    manager.updateDisplays();
                    test.assertValueEqual(visitor.labels, Set.of(visitor.watched), "Visitor label after reveal");
                    var whitelist = test.getLevel().getServer().getPlayerList().getWhiteList();
                    var account = owner.player.nameAndId();
                    try {
                        whitelist.remove(account);
                        manager.updateDisplays();
                        test.assertTrue(visitor.labels.isEmpty(), "Retained label after owner access revoked");
                    } finally {
                        whitelist.add(new net.minecraft.server.players.UserWhiteListEntry(account));
                    }
                    respawn(test, owner.player);
                }).thenExecuteAfter(3, () -> {
                    var current = owner.player.connection.player;
                    test.assertTrue(manager.owner(ID).orElseThrow() == current && manager.body(ID).orElseThrow() == bot,
                            "Replacement did not inherit the living body");
                    test.assertValueEqual(MineBotCommand.dispatch(current, "command deliver MB-Give"), 0, "Death replay");
                    test.assertTrue(owner.message.contains("No verified mining drops"), owner.message);
                    test.assertValueEqual(MineBotCommand.dispatch(current, "command follow MB-Give"), 1, owner.message);
                    replayRespawn(test, manager, current, bot, owner.player, current);
                    manager.onLeave(owner.player);
                    manager.onTransition(owner.player, "death");
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command stop MB-Give"), 0, "Stale command");
                    test.assertValueEqual(manager.task(ID).orElseThrow().plan().getFirst().action(), "follow",
                            "Stale callback cancelled follow");
                });
        for (String order : List.of("follow", "wait", "stop")) {
            seq.thenExecute(() -> {
                var current = owner.player.connection.player;
                test.assertValueEqual(MineBotCommand.dispatch(current, "command " + order + " MB-Give"), 1, owner.message);
                die(test, current);
            }).thenExecuteAfter(2, () -> {
                respawn(test, owner.player.connection.player);
                if (order.equals("follow")) owner.player.connection.player.setRemainingFireTicks(55);
            }).thenExecuteAfter(3, () -> {
                if (order.equals("follow")) {
                    var slotAfterDeath = manager.task(ID).orElseThrow();
                    test.assertTrue(slotAfterDeath.followPending() && slotAfterDeath.active().isEmpty(),
                            "Follow ran before the owner's landing was safe");
                    owner.player.connection.player.clearFire();
                }
            }).thenExecuteAfter(5, () -> {
                var resumed = manager.task(ID).orElseThrow();
                test.assertTrue(manager.body(ID).orElseThrow() == bot, "Replaced body");
                if (order.equals("follow")) {
                    test.assertTrue(resumed.active().isPresent() && resumed.plan().getFirst().action().equals("follow"),
                            resumed.status());
                } else {
                    test.assertTrue(resumed.held() && resumed.active().isEmpty(), "Lost " + order);
                    test.assertValueEqual(resumed.status(), order.equals("wait") ? "waiting" : "stopped", "Hold");
                }
            });
        }
        for (boolean waitOnSecondDeath : List.of(true, false)) {
            String order = waitOnSecondDeath ? "follow" : "wait";
            seq.thenExecute(() -> {
                var first = owner.player.connection.player;
                test.assertValueEqual(MineBotCommand.dispatch(first, "command " + order + " MB-Give"), 1, owner.message);
                die(test, first);
                respawn(test, first);
                var middle = first.connection.player;
                test.assertTrue(manager.task(ID).isEmpty(), "First replacement acquired execution before validation");
                die(test, middle);
                if (!waitOnSecondDeath) respawn(test, middle);
                test.assertTrue(manager.task(ID).isEmpty(), "Early execution after second death");
            }).thenExecuteAfter(3, () -> {
                test.assertTrue(manager.isOnlineBody(bot), "Lost original body across a rapid second death");
                if (waitOnSecondDeath) {
                    test.assertTrue(manager.task(ID).isEmpty(), "Dead replacement retained execution");
                    respawn(test, owner.player.connection.player);
                }
            }).thenExecuteAfter(3, () -> {
                var last = owner.player.connection.player;
                test.assertTrue(manager.body(ID).orElseThrow() == bot && manager.owner(ID).orElseThrow() == last,
                        "Second replacement did not inherit the original body");
                var resumed = manager.task(ID).orElseThrow();
                if (waitOnSecondDeath) test.assertTrue(resumed.continuousFollow(), "Lost follow after two deaths");
                else test.assertTrue(resumed.held() && resumed.status().equals("waiting"), "Lost wait after two deaths");
            });
        }
        var previous = new ServerPlayer[1];
        seq.thenExecute(() -> {
            var current = owner.player.connection.player;
            previous[0] = current;
            die(test, current);
            respawn(test, current);
            // This world is not hardcore. Ordinary spectator owners retain their command authority.
            current.connection.player.setGameMode(GameType.SPECTATOR);
            test.assertTrue(CommandAccess.eligible(current.connection.player), "Spectator lost control");
        }).thenExecuteAfter(3, () -> {
            test.assertTrue(manager.isOnlineBody(bot), "Spectator lost the body");
            test.assertFalse(manager.requireTask(ID).continuousFollow() || manager.requireTask(ID).followPending(),
                    "Spectator revived a follow");
            manager.leave(ID);
        });
        seq.thenWaitUntil(() -> test.assertValueEqual(manager.state(ID), SessionManager.State.OFFLINE, "Logout"))
                .thenExecute(() -> {
                    var old = owner.player.connection.player;
                    old.connection.onDisconnect(new DisconnectionDetails(Component.literal("Reconnect")));
                    try {
                        new OverheadTest.Viewer(test, root.west(2).south(), old.getGameProfile());
                    } catch (ReflectiveOperationException error) {
                        throw new AssertionError(error);
                    }
                    owner.fixture.joinActive(ID);
                }).thenWaitUntil(() -> test.assertTrue(manager.body(ID).isPresent(), "Joining after reconnect"))
                .thenExecuteAfter(3, () -> {
                    var current = manager.owner(ID).orElseThrow();
                    var restored = manager.body(ID).orElseThrow();
                    var old = owner.player.connection.player;
                    test.assertTrue(current.connection != old.connection && current.getUUID().equals(old.getUUID()),
                            "Expected a fresh connection for the same owner");
                    test.assertTrue(restored != bot && restored.getUUID().equals(bot.getUUID()), "Wrong restored body");
                    test.assertValueEqual(MineBotCommand.dispatch(current, "command follow MB-Give"), 1, "Reconnect follow");
                    replayRespawn(test, manager, current, restored, previous[0], old);
                    replayRespawn(test, manager, current, restored, old, current);
                });
    }

    private static void replayRespawn(GameTestHelper test, SessionManager manager, ServerPlayer owner,
                                      ServerPlayer bot, ServerPlayer previous, ServerPlayer replacement) {
        var slot = manager.task(ID).orElseThrow();
        var ticket = slot.active().orElseThrow();
        manager.onOwnerRespawn(previous, replacement);
        test.assertTrue(manager.owner(ID).orElse(null) == owner && manager.body(ID).orElse(null) == bot
                && manager.task(ID).orElse(null) == slot && slot.isCurrent(ticket) && slot.continuousFollow(),
                "Stale respawn changed the owner, body or active follow");
    }

    private static void die(GameTestHelper test, ServerPlayer player) {
        player.setRespawnPosition(new ServerPlayer.RespawnConfig(
                LevelData.RespawnData.of(player.level().dimension(), player.blockPosition(), 0, 0), true), false);
        test.assertTrue(player.hurtServer(player.level(), player.level().damageSources().genericKill(), Float.MAX_VALUE),
                "Lethal damage refused");
    }

    private static void respawn(GameTestHelper test, ServerPlayer player) {
        player.connection.handleClientCommand(new ServerboundClientCommandPacket(
                ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
        player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        test.assertTrue(player.connection.player != player && player.connection.player.isAlive(), "Missing replacement");
    }

    private static void mixed(GameTestHelper test, GameTestSequence seq, OverheadTest.Viewer owner,
                              ServerPlayer bot, TaskSlot slot, BlockPos root) {
        var level = bot.level();
        var inv = bot.getInventory();
        seq.thenExecute(() -> {
            prepare(owner, bot, root);
            inv.setSelectedItem(new ItemStack(Items.IRON_PICKAXE));
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command mine MB-Give iron 1"), 1, owner.message);
        }).thenWaitUntil(() -> test.assertTrue(level.getBlockState(root).isAir(), slot.status()))
                .thenExecute(() -> {
                    var drop = level.getEntitiesOfClass(ItemEntity.class, new AABB(root).inflate(1)).getFirst();
                    var gift = new ItemEntity(level, drop.getX(), drop.getY(), drop.getZ(),
                            new ItemStack(Items.RAW_IRON, 4));
                    drop.setDeltaMovement(Vec3.ZERO);
                    gift.setDeltaMovement(Vec3.ZERO);
                    drop.setPickUpDelay(100);
                    gift.setPickUpDelay(100);
                    level.addFreshEntity(gift);
                }).thenWaitUntil(() -> test.assertTrue(level.getEntitiesOfClass(ItemEntity.class,
                        new AABB(root).inflate(2)).stream().anyMatch(item -> item.getItem().getCount() == 5),
                        "Waiting for actual merge"))
                .thenWaitUntil(() -> test.assertValueEqual(inv.countItem(Items.RAW_IRON), 5, "Merged pickup"))
                .thenExecute(() -> {
                    owner.player.snapTo(Vec3.atBottomCenterOf(root.north(3).west()), 0, 0);
                    test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command deliver MB-Give"), 0, "Mixed credit");
                    test.assertTrue(owner.message.contains("Mixed"), owner.message);
                });
    }
}
