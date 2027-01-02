package dev.minebot;

import dev.minebot.OverheadTest.Viewer;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.MineBotCommand;
import dev.minebot.nav.FollowTask;
import dev.minebot.skill.Bridge;
import dev.minebot.task.Outcome.State;
import dev.minebot.task.Runner;
import dev.minebot.task.Step;
import dev.minebot.task.TaskSlot;
import dev.minebot.task.Ticket;
import dev.minebot.world.Observation;
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

public final class TripTest {
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000130"));
    private GameTestHelper test;
    private Viewer owner, visitor;
    private BlockPos ore;
    private SessionManager manager;
    private ServerPlayer bot;
    private TaskSlot slot;

    @GameTest(environment = "minebot-gametest:trip", maxTicks = 2000)
    public void endToEndWithoutModel(GameTestHelper test) throws ReflectiveOperationException {
        this.test = test;
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        // Reproduce the edge where an owner ray crosses into the next chunk.
        var origin = test.absolutePos(new BlockPos(6, 54, 8));
        ore = origin.south(15 - (origin.getZ() & 15)).immutable();
        for (var floor : BlockPos.betweenClosed(ore.offset(-6, -1, -8), ore.offset(6, -1, 4)))
            test.getLevel().setBlockAndUpdate(floor, Blocks.STONE.defaultBlockState());
        var camp = ore.north(3);
        owner = new Viewer(test, camp.west(2), "Captain");
        visitor = new Viewer(test, ore.south(4).west(5), "Guest");
        var ownerId = owner.player.getUUID();
        var world = server.getWorldPath(LevelResource.ROOT);
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var dir = Files.createDirectory(world.resolve("trip-test"));
                var name = world.toAbsolutePath().normalize().getFileName();
                var config = Files.writeString(dir.resolve("bots.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000130","name":"MB-Scout",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(name, ID.value(), ownerId, camp.getX(), camp.getY(), camp.getZ()));
                Files.writeString(dir.resolve("policy.json"), """
                        {"enableAI":false,"administrators":["%s"],"allowedWorlds":["%s"],
                        "allowedRegions":[{"world":"%s","dimension":"minecraft:overworld",
                        "min":[%d,%d,%d],"max":[%d,%d,%d]}],"deniedRegions":[]}
                        """.formatted(ownerId, name, name, camp.getX() - 6, camp.getY() - 1, camp.getZ() - 5,
                                camp.getX() + 11, camp.getY() + 2, camp.getZ() + 7));
                return SessionFixture.prepareSession(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        owner.fixture.whenActive(test, loaded, sessions -> {
            manager = sessions;
            owner.fixture.loadCourse(test, ore.offset(-6, 0, -8), ore.offset(11, 0, 4))
                    .thenExecuteAfter(1, () -> owner.fixture.joinActive(ID))
                    .thenWaitUntil(() -> test.assertTrue(manager.body(ID).isPresent(), "Joining"))
                    .thenExecuteAfter(3, this::exercise);
        });
    }

    private void command(String action, int expected) {
        int actual = MineBotCommand.dispatch(owner.player, action);
        test.assertValueEqual(actual, expected, action + " -> " + owner.message);
    }

    private void exercise() {
        slot = manager.task(ID).orElseThrow();
        bot = manager.body(ID).orElseThrow();
        test.assertValueEqual(MineBotCommand.dispatch(owner.player, "bot rename MB-Scout MineBot"), 1, owner.message);
        owner.fixture.awaitProfiles();
        test.assertValueEqual(MineBotCommand.dispatch(visitor.player, "command stop MineBot"), 0, "Visitor took control");
        // Count and fail closed on HTTP(S) attempts for this exclusive headless test only.
        var apiCalls = new AtomicInteger();
        var original = ProxySelector.getDefault();
        owner.fixture.defer(() -> ProxySelector.setDefault(original));
        ProxySelector.setDefault(new ProxySelector() {
            @Override public List<Proxy> select(URI uri) {
                if ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())) {
                    apiCalls.incrementAndGet();
                    throw new IllegalStateException("Network disabled");
                }
                return List.of(Proxy.NO_PROXY);
            }
            @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) {}
        });
        command("bot status MineBot", 1);
        test.assertTrue(owner.message.contains("Not configured"), "Missing local model status for administrator");
        test.assertValueEqual(MineBotCommand.dispatch(visitor.player, "bot status MineBot"), 0, "Visitor received status");
        test.assertFalse(visitor.message.contains("Not configured"), "Visitor saw administrator-only details");
        command("command follow MineBot", 1);
        command("command wait MineBot", 1);
        command("command return MineBot", 1);
        var seq = test.startSequence();
        seq.thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()));
        sealedStance(seq);
        seq.thenExecute(this::invalidBridgeOnConfirm);
        vetoedMining(seq);
        interruptedBeforePickup(seq);
        var warnings = new ArrayList<String>();
        interruptedMining(seq, false, warnings);
        interruptedMining(seq, true, warnings);
        for (var cause : List.of("ore", "fall", "footing", "unverified")) cancelledPause(seq, cause, warnings);
        seq.thenExecute(() -> test.assertTrue(warnings.isEmpty(), warnings.toString()));
        uncertainToss(seq);
        trip(seq);
        failedSecondOre(seq);
        resumedPlan(seq);
        preview(seq);
        seq.thenExecute(() -> test.assertValueEqual(apiCalls.get(), 0, "Unexpected HTTP attempt")).thenSucceed();
    }

    private void prepare(int count) {
        bot.level().getEntitiesOfClass(ItemEntity.class, new AABB(ore).inflate(8)).forEach(ItemEntity::discard);
        bot.snapTo(Vec3.atBottomCenterOf(ore.north(3)), 0, 0);
        bot.setOnGround(true);
        owner.player.snapTo(Vec3.atBottomCenterOf(ore.north(3).west(2)), 0, 0);
        bot.getInventory().clearContent();
        bot.getInventory().setSelectedItem(new ItemStack(Items.IRON_PICKAXE));
        for (int x = -1; x <= 1; x++)
            bot.level().setBlockAndUpdate(ore.east(x),
                    (x == 0 || x == -1 && count >= 2 || count == 3 ? Blocks.IRON_ORE : Blocks.AIR).defaultBlockState());
        owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
    }

    private void sealedStance(GameTestSequence seq) {
        var walls = new ArrayList<BlockPos>();
        walls.add(ore.above(2));
        for (var base : List.of(ore.north(2), ore.north().east(), ore.north().west()))
            for (int y = 0; y < 3; y++) walls.add(base.above(y));
        seq.thenExecute(() -> {
            prepare(1);
            walls.forEach(p -> bot.level().setBlockAndUpdate(p, Blocks.STONE.defaultBlockState()));
            bot.snapTo(Vec3.atBottomCenterOf(ore.north(7)), 0, 0);
            owner.player.snapTo(Vec3.atBottomCenterOf(ore.east(3)), 0, 0);
            owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
            command("command mine MineBot iron 1", 1);
        }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(slot.outcome().state(), State.DONE, slot.status());
                    test.assertValueEqual(bot.getInventory().countItem(Items.RAW_IRON), 1, "Alternate stance");
                    for (var p : walls) {
                        test.assertTrue(bot.level().getBlockState(p).is(Blocks.STONE), "Barrier edited");
                        bot.level().removeBlock(p, false);
                    }
                });
    }

    private void invalidBridgeOnConfirm() {
        prepare(1);
        var lip = ore.east(6);
        owner.player.snapTo(Vec3.atBottomCenterOf(lip).add(-2.25, 0, 0), -90, 36);
        bot.getInventory().setItem(12, new ItemStack(Items.COBBLESTONE, 3));
        var ticket = slot.begin(UUID.randomUUID());
        var target = manager.watch().lockBridge(owner.player, ticket, 3).orElseThrow();
        test.assertTrue(slot.accept(ticket, List.of(new Step("bridge", "pointed", 3))), "No bridge order");
        var confirming = new AtomicBoolean();
        // The confirmation clock runs after the initial site check and before the supply check.
        var bridge = new Bridge(manager, new FollowTask(manager), target, () -> {
            if (confirming.get()) {
                bot.getInventory().clearContent();
                visitor.player.snapTo(Vec3.atBottomCenterOf(lip.east()), 0, 0);
            }
            return 1;
        });
        var view = Observation.local(bot.position(), owner.player.position(), "", Set.of(), null);
        test.assertTrue(bridge.preview(ticket, view, 3) != null, "No bridge preview");
        // Install only this test's clock-controlled bridge in the live command path.
        try {
            var work = Runner.class.getDeclaredField("work");
            var activeBridge = Runner.Work.class.getDeclaredField("bridge");
            work.setAccessible(true);
            activeBridge.setAccessible(true);
            @SuppressWarnings("unchecked")
            var jobs = (Function<BotId, Runner.Work>) work.get(manager.runner());
            activeBridge.set(jobs.apply(ID), bridge);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
        confirming.set(true);
        owner.literals.clear();
        visitor.literals.clear();
        command("command confirm MineBot", 0);
        test.assertTrue(owner.literals.size() == 1 && owner.message.contains("MineBot stopped because")
                && owner.message.contains("occupied") && owner.message.contains("Placed 0 of 3"),
                "Expected one private bridge cancellation: " + owner.literals);
        test.assertTrue(slot.outcome().state() == State.CANCELLED && slot.pause().isEmpty()
                && visitor.literals.isEmpty(), "Retained a cancelled bridge or disclosed its progress");
        visitor.player.snapTo(Vec3.atBottomCenterOf(ore.south(4).west(5)), 0, 0);
    }

    private enum Veto { STOP, REPLACE, AFTER_PAUSE, IMMEDIATE }

    private void vetoedMining(GameTestSequence seq) {
        var intercept = new AtomicReference<Runnable>();
        var id = bot.getUUID();
        PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, entity) -> {
            if (!id.equals(player.getUUID())) return true;
            var veto = intercept.getAndSet(null);
            if (veto == null) return true;
            veto.run();
            return false;
        });
        owner.fixture.defer(() -> intercept.set(null));
        for (var mode : Veto.values()) {
            var withdrawn = new AtomicReference<ItemStack>();
            seq.thenExecute(() -> {
                prepare(1);
                intercept.set(() -> {
                    var bag = bot.getInventory();
                    withdrawn.set(bag.removeItemNoUpdate(bag.getSelectedSlot()));
                    if (mode != Veto.AFTER_PAUSE)
                        bot.level().setBlockAndUpdate(ore.above(), Blocks.SAND.defaultBlockState());
                    if (mode == Veto.STOP) manager.stop(owner.player.getUUID(), ID);
                    if (mode == Veto.REPLACE)
                        manager.runner().issue(owner.player.getUUID(), ID, new Step("follow", "owner", 0));
                });
                command("command mine MineBot iron 1", 1);
                owner.literals.clear();
                visitor.literals.clear();
            }).thenWaitUntil(() -> test.assertTrue(withdrawn.get() != null, "Waiting for veto: " + slot.status()));
            if (mode == Veto.AFTER_PAUSE) {
                seq.thenExecute(() -> {
                    test.assertTrue(slot.pause().isPresent() && !slot.pause().orElseThrow().gaps().isEmpty(),
                            "Expected an established supply pause");
                    owner.literals.clear();
                    bot.level().setBlockAndUpdate(ore.above(), Blocks.SAND.defaultBlockState());
                }).thenExecuteAfter(1, () -> checkVeto(mode));
            } else seq.thenExecute(() -> checkVeto(mode));
            seq.thenExecuteAfter(5, () -> {
                checkVeto(mode);
                test.assertTrue(withdrawn.get().is(Items.IRON_PICKAXE) && withdrawn.get().getDamageValue() == 0
                        && bot.getInventory().isEmpty() && bot.level().getBlockState(ore).is(Blocks.IRON_ORE)
                        && bot.level().getBlockState(ore.above()).is(Blocks.SAND), "Vetoed dig changed stock or ore");
                bot.level().removeBlock(ore.above(), false);
                if (mode == Veto.REPLACE) command("command stop MineBot", 1);
            });
        }
    }

    private void checkVeto(Veto mode) {
        test.assertTrue(visitor.literals.isEmpty(), "Leaked progress: " + visitor.literals);
        test.assertTrue(slot.pause().isEmpty() && slot.pending().isEmpty(), "Stale supply pause");
        if (mode == Veto.STOP || mode == Veto.REPLACE) {
            test.assertTrue(owner.literals.isEmpty(), "Stale receipt: " + owner.literals);
            if (mode == Veto.STOP) test.assertTrue(slot.held() && slot.active().isEmpty(), "Ignored stop");
            else test.assertTrue(slot.outcome().state() == State.RUNNING
                    && slot.plan().getFirst().action().equals("follow"), "Lost replacement order");
            return;
        }
        test.assertTrue(slot.outcome().state() == State.CANCELLED && slot.outcome().completed() == 0
                && slot.active().isEmpty() && slot.plan().isEmpty(), "Expected cancellation: " + slot.status());
        test.assertTrue(owner.literals.size() == 1 && owner.literals.getFirst().contains("MineBot stopped because")
                && owner.literals.getFirst().contains("fall") && owner.literals.getFirst().contains("Mined 0 of 1")
                && owner.literals.getFirst().contains("Collected 0 items"),
                mode + " expected one private cancellation receipt: " + owner.literals);
    }

    private void interruptedBeforePickup(GameTestSequence seq) {
        var position = new AtomicReference<Vec3>();
        seq.thenExecute(() -> {
            prepare(3);
            bot.getInventory().setItem(5, new ItemStack(Items.RAW_IRON, 5));
            owner.literals.clear();
            visitor.literals.clear();
            install(3);
        }).thenWaitUntil(() -> test.assertTrue(bot.level().isEmptyBlock(ore), slot.status()))
                .thenExecute(() -> {
                    test.assertTrue(slot.active().isPresent(), "Mining ended before the first pickup");
                    test.assertValueEqual(slot.plan(), List.of(new Step("mine_iron", "pointed", 3), RETURN, DELIVER),
                            "Missing return and delivery steps");
                    checkUncollectedIron();
                    position.set(bot.position());
                    visitor.player.snapTo(Vec3.atBottomCenterOf(ore.west().above()), 0, 0);
                }).thenExecuteAfter(1, () -> {
                    checkPickupCancellation(position.get());
                    visitor.player.snapTo(Vec3.atBottomCenterOf(ore.south(4).west(5)), 0, 0);
                }).thenExecuteFor(199, () -> checkPickupCancellation(position.get())).thenExecute(() -> {
                    checkPickupCancellation(position.get());
                    command("command resume MineBot", 0);
                });
    }

    private void checkPickupCancellation(Vec3 position) {
        test.assertValueEqual(slot.outcome().state(), State.CANCELLED, "Stop before pickup: " + slot.status());
        test.assertTrue(slot.active().isEmpty() && slot.plan().isEmpty() && slot.pause().isEmpty()
                && slot.pending().isEmpty() && bot.zza == 0, "Continued mining or walking to the drop");
        test.assertTrue(bot.position().distanceToSqr(position) < 1e-6, "Moved after the visitor arrived");
        test.assertValueEqual(owner.literals, List.of(
                "MineBot · Mining up to 3 iron ore.",
                "MineBot stopped because the footing could give way. Mined 1 of 3. Collected 0 items."),
                "Expected one private receipt before pickup");
        test.assertValueEqual(visitor.literals, List.of("Watch out! the footing could give way."),
                "Expected one anonymous warning without progress");
        checkUncollectedIron();
    }

    private void checkUncollectedIron() {
        test.assertValueEqual(slot.outcome().completed(), 1, "First ore broken");
        test.assertTrue(bot.level().isEmptyBlock(ore) && bot.level().getBlockState(ore.west()).is(Blocks.IRON_ORE)
                && bot.level().getBlockState(ore.east()).is(Blocks.IRON_ORE), "Expected only the first ore removed");
        test.assertTrue(bot.getMainHandItem().is(Items.IRON_PICKAXE) && bot.getMainHandItem().getDamageValue() == 1,
                "Expected one use of the pickaxe");
        var drops = bot.level().getEntitiesOfClass(ItemEntity.class, new AABB(ore).inflate(8),
                item -> item.getItem().is(Items.RAW_IRON));
        test.assertTrue(drops.size() == 1 && drops.getFirst().getItem().getCount() == 1, "Expected one loose raw iron");
        test.assertValueEqual(bot.getInventory().countItem(Items.RAW_IRON), 5, "Changed original stock");
        test.assertValueEqual(bot.getHealth(), bot.getMaxHealth(), "Bot hurt during mining");
        for (var player : List.of(owner.player, visitor.player)) {
            test.assertValueEqual(player.getInventory().countItem(Items.RAW_IRON), 0, "Player picked up the drop");
            test.assertValueEqual(player.getHealth(), player.getMaxHealth(), "Player hurt during mining");
        }
    }

    private void interruptedMining(GameTestSequence seq, boolean damage, List<String> warnings) {
        seq.thenExecute(() -> {
            prepare(3);
            bot.getInventory().setItem(5, new ItemStack(Items.RAW_IRON, 5));
            install(3);
        }).thenWaitUntil(() -> test.assertValueEqual(bot.getInventory().countItem(Items.RAW_IRON), 6, slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(slot.outcome().completed(), 1, "First ore pickup");
                    owner.literals.clear();
                    visitor.literals.clear();
                    if (damage) {
                        var player = owner.player;
                        GameTestApi.resetDamageTimers(player);
                        float before = player.getHealth();
                        player.hurtServer(player.level(), player.damageSources().generic(), 1);
                        test.assertTrue(player.getHealth() < before, "Damage did not land");
                    } else visitor.player.snapTo(Vec3.atBottomCenterOf(ore.west().above()), 0, 0);
                }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecute(() -> {
                    if (!damage) test.assertTrue(visitor.literals.stream().anyMatch(s -> s.contains("footing")),
                            "No warning for the player on the ore");
                    visitor.player.snapTo(Vec3.atBottomCenterOf(ore.south(4).west(5)), 0, 0);
                }).thenExecuteAfter(20, () -> {
                    test.assertTrue(slot.plan().isEmpty() && slot.pause().isEmpty() && bot.zza == 0, "Restarted task");
                    test.assertTrue(bot.level().getBlockState(ore.west()).is(Blocks.IRON_ORE)
                            && bot.level().getBlockState(ore.east()).is(Blocks.IRON_ORE), "Mined after interruption");
                    test.assertValueEqual(bot.getInventory().countItem(Items.RAW_IRON), 6, "Unexpected delivery");
                    checkNotice(damage ? "damage" : "footing", warnings);
                });
    }

    private void checkNotice(String reason, List<String> warnings) {
        if (owner.literals.size() != 1 || !owner.literals.getFirst().contains(reason)
                || !owner.literals.getFirst().contains("Mined 1 of 3")
                || !owner.literals.getFirst().contains("Collected 1 item"))
            warnings.add(reason + " -> " + owner.literals);
        test.assertFalse(visitor.literals.stream().anyMatch(s -> s.contains("1 of 3") || s.contains("Collected")
                || s.contains("item")), "Leaked private progress");
    }

    private void cancelledPause(GameTestSequence seq, String cause, List<String> warnings) {
        seq.thenExecute(() -> {
            prepare(3);
            var pick = bot.getMainHandItem();
            pick.setDamageValue(pick.getMaxDamage() - 1);
            command("command mine MineBot iron 3", 1);
        }).thenWaitUntil(() -> test.assertTrue(slot.pause().isPresent(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(slot.outcome().completed(), 1, "Broken tool");
                    owner.literals.clear();
                    visitor.literals.clear();
                    switch (cause) {
                        case "ore" -> {
                            bot.level().removeBlock(ore.east(), false);
                            bot.level().setBlockAndUpdate(ore.east(), Blocks.IRON_ORE.defaultBlockState());
                        }
                        case "fall" -> bot.level().setBlockAndUpdate(ore.west().above(), Blocks.SAND.defaultBlockState());
                        default -> {
                            if (cause.equals("unverified")) bot.getInventory().clearContent();
                            visitor.player.snapTo(Vec3.atBottomCenterOf(ore.east().above()), 0, 0);
                        }
                    }
                }).thenExecuteAfter(8, () -> {
                    test.assertTrue(slot.active().isEmpty(), "Stale supply pause");
                    visitor.player.snapTo(Vec3.atBottomCenterOf(ore.south(4).west(5)), 0, 0);
                    bot.level().removeBlock(ore.west().above(), false);
                    bot.getInventory().setSelectedItem(new ItemStack(Items.IRON_PICKAXE));
                }).thenExecuteAfter(8, () -> {
                    if (cause.equals("unverified")) {
                        if (owner.literals.size() != 1 || !owner.message.contains("Mined 1 of 3")
                                || !owner.message.contains("unverified") || owner.message.contains("Collected"))
                            warnings.add("uncertain -> " + owner.literals);
                        test.assertFalse(visitor.literals.stream().anyMatch(text -> text.contains("unverified")),
                                "Disclosed item history");
                    } else checkNotice(cause, warnings);
                    test.assertTrue(slot.active().isEmpty() && slot.pause().isEmpty()
                            && bot.getMainHandItem().getDamageValue() == 0 && bot.level().getBlockState(ore.east()).is(Blocks.IRON_ORE)
                            && bot.level().getBlockState(ore.west()).is(Blocks.IRON_ORE), "Resumed on clearance");
                    command("command resume MineBot", 0);
                });
    }

    private void uncertainToss(GameTestSequence seq) {
        var tamper = new AtomicBoolean();
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            if (entity instanceof ItemEntity item && item.getItem().is(Items.RAW_IRON)
                    && tamper.getAndSet(false))
                item.getItem().set(DataComponents.CUSTOM_NAME, Component.literal("Altered during toss"));
        });
        owner.fixture.defer(() -> tamper.set(false));
        seq.thenExecute(() -> {
            prepare(1);
            command("command mine MineBot iron 1", 1);
        }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecute(() -> {
                    owner.player.snapTo(Vec3.atBottomCenterOf(ore.north(3)), 0, 0);
                    tamper.set(true);
                    command("command retreat MineBot", 1);
                    command("command deliver MineBot", 1);
                }).thenExecuteAfter(3, () -> {
                    test.assertFalse(tamper.get(), "Did not intercept a real throw");
                    test.assertValueEqual(slot.outcome().state(), State.BLOCKED, slot.status());
                    test.assertTrue(owner.message.contains("unknown") && owner.message.contains("Verified 0 items"),
                            owner.message);
                    command("command deliver MineBot", 0);
                });
    }

    private static final Step RETURN = new Step("return_to_owner", "owner", 0);
    private static final Step DELIVER = new Step("deliver", "owner", 0);

    private Ticket install(int n) {
        var ticket = slot.begin(UUID.randomUUID());
        var lock = manager.watch().lockIron(owner.player, ticket, n);
        test.assertTrue(lock.isPresent(), "Failed to lock original vein at " + ore + " from " + owner.player.position());
        test.assertValueEqual(lock.orElseThrow().positions().size(), n, "Original visible vein");
        var plan = List.of(new Step("mine_iron", "pointed", n), RETURN, DELIVER);
        test.assertTrue(manager.runner().install(ticket, plan), "Plan rejected");
        return ticket;
    }

    private void trip(GameTestSequence seq) {
        var finishedSteps = new AtomicInteger();
        seq.thenExecute(() -> {
            prepare(3);
            command("command mine MineBot iron 1", 1);
        }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(bot.getInventory().countItem(Items.RAW_IRON), 1, "Prior stock");
                    command("command follow MineBot", 1);
                }).thenExecuteAfter(3, () -> {
                    bot.snapTo(Vec3.atBottomCenterOf(ore.north(3)), 0, 0);
                    bot.setOnGround(true);
                    owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore.west()));
                    install(1);
                    owner.player.snapTo(Vec3.atBottomCenterOf(ore.west().north(7)), 0, 0);
                }).thenWaitUntil(() -> test.assertTrue(slot.plan().size() < 3, slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(bot.getInventory().countItem(Items.RAW_IRON), 2, "New ore pickup");
                    test.assertValueEqual(slot.plan(), List.of(RETURN, DELIVER), "Missing return and delivery");
                    finishedSteps.incrementAndGet();
                }).thenWaitUntil(() -> test.assertTrue(slot.plan().size() < 2, slot.status()))
                .thenExecute(() -> {
                    test.assertTrue(bot.distanceToSqr(owner.player) <= 12.25, "Not back yet");
                    test.assertValueEqual(bot.getInventory().countItem(Items.RAW_IRON), 2, "Same-tick throw");
                    finishedSteps.incrementAndGet();
                }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(slot.outcome().state(), State.DONE, slot.status());
                    test.assertValueEqual(slot.outcome().completed(), 1, "Last order only");
                    test.assertValueEqual(bot.getInventory().countItem(Items.RAW_IRON), 1, "Spent prior stock");
                    finishedSteps.incrementAndGet();
                    test.assertValueEqual(finishedSteps.get(), 3, "Missing step");
                    test.assertTrue(slot.plan().isEmpty() && slot.pending().isEmpty() && bot.zza == 0, "Still active");
                    command("command deliver MineBot", 0);
                });
    }

    private void failedSecondOre(GameTestSequence seq) {
        seq.thenExecute(() -> {
            prepare(2);
            command("command follow MineBot", 1);
            var follow = slot.active().orElseThrow();
            for (var bad : List.of(List.of(new Step("follow", "owner", 0), RETURN),
                    List.of(new Step("retreat", "owner", 0), RETURN),
                    List.of(new Step("bridge_preview", "pointed", 3), RETURN),
                    List.of(new Step("mine_iron", "pointed", 2)),
                    List.of(new Step("return_to_owner", "visitor", 0)),
                    List.of(new Step("deliver", "owner", 12)),
                    List.of(new Step("confirm", "self", 0)))) {
                var t = slot.begin(UUID.randomUUID());
                test.assertFalse(manager.runner().install(t, bad), "Accepted " + bad);
                test.assertTrue(slot.isCurrent(follow) && slot.pending().isEmpty(), "Invalid plan replaced follow");
            }
            var changed = slot.begin(UUID.randomUUID());
            test.assertTrue(manager.watch().lockIron(owner.player, changed, 2).isPresent(), "Missing original vein");
            bot.level().removeBlock(ore.west(), false);
            bot.level().setBlockAndUpdate(ore.west(), Blocks.IRON_ORE.defaultBlockState());
            test.assertFalse(manager.runner().install(changed, List.of(new Step("mine_iron", "pointed", 2))),
                    "Reacquired changed ore while accepting the plan");
            test.assertTrue(slot.isCurrent(follow), "Stale target cancelled safe follow");
            var t = install(2);
            test.assertFalse(manager.runner().install(t, List.of(RETURN)), "Accepted duplicate");
        }).thenWaitUntil(() -> test.assertValueEqual(slot.outcome().completed(), 1, slot.status()))
                .thenExecute(() -> {
                    bot.level().removeBlock(ore.west(), false);
                    bot.level().setBlockAndUpdate(ore.west(), Blocks.IRON_ORE.defaultBlockState());
                }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecuteAfter(4, () -> {
                    test.assertValueEqual(slot.outcome().state(), State.BLOCKED, slot.status());
                    test.assertValueEqual(bot.getInventory().countItem(Items.RAW_IRON), 1, "Unexpected delivery");
                    test.assertTrue(bot.level().getBlockState(ore.west()).is(Blocks.IRON_ORE), "Replaced ore broken");
                    command("command resume MineBot", 0);
                });
    }

    private void resumedPlan(GameTestSequence seq) {
        seq.thenExecute(() -> {
            prepare(3);
            var pick = bot.getMainHandItem();
            pick.setDamageValue(pick.getMaxDamage() - 1);
            install(3);
        }).thenWaitUntil(() -> test.assertTrue(slot.pause().isPresent(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(slot.plan().size(), 3, "Lost pending steps");
                    test.assertValueEqual(slot.outcome().completed(), 1, "Partial mining");
                    bot.getInventory().setItem(12, new ItemStack(Items.IRON_PICKAXE));
                }).thenExecuteAfter(4, () -> {
                    var old = slot.active().orElseThrow();
                    command("command resume MineBot", 1);
                    test.assertFalse(slot.isCurrent(old), "Replayed paused ticket");
                    owner.player.snapTo(Vec3.atBottomCenterOf(ore.north(7)), 0, 0);
                }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(slot.outcome().state(), State.DONE, slot.status());
                    test.assertValueEqual(slot.outcome().completed(), 3, "Original mining receipts lost");
                    test.assertValueEqual(bot.getInventory().countItem(Items.RAW_IRON), 0, "Did not toss all three");
                    command("command deliver MineBot", 0);
                });
    }

    private void preview(GameTestSequence seq) {
        var lip = ore.east(6);
        seq.thenExecute(() -> {
            prepare(1);
            bot.getInventory().setItem(12, new ItemStack(Items.COBBLESTONE, 3));
            owner.player.snapTo(Vec3.atBottomCenterOf(lip).add(-2.25, 0, 0), -90, 36);
            var t = slot.begin(UUID.randomUUID());
            test.assertTrue(manager.watch().lockBridge(owner.player, t, 3).isPresent(), "Missing bridge sample");
            test.assertTrue(manager.runner().install(t, List.of(RETURN,
                    new Step("bridge_preview", "pointed", 3))), "Bridge rejected");
            owner.player.setYRot(90);
        }).thenWaitUntil(() -> test.assertValueEqual(slot.outcome().state(), State.AWAIT_CONFIRM, slot.status()))
                .thenExecuteAfter(5, () -> {
                    test.assertTrue(owner.message.contains("confirm"), owner.message);
                    test.assertValueEqual(bot.getInventory().countItem(Items.COBBLESTONE), 3, "Auto-confirmed");
                    command("command stop MineBot", 1);
                    command("command confirm MineBot", 0);
                    test.assertTrue(slot.active().isEmpty() && slot.plan().isEmpty(), "Retained preview");
                    owner.player.snapTo(Vec3.atBottomCenterOf(lip).add(-2.25, 0, 0), -90, 36);
                    command("command bridge MineBot 3", 1);
                    test.assertValueEqual(bot.getInventory().countItem(Items.COBBLESTONE), 3, "Preview spent stock");
                    command("command confirm MineBot", 1);
                }).thenWaitUntil(() -> test.assertTrue(slot.active().isEmpty(), slot.status()))
                .thenExecute(() -> {
                    test.assertValueEqual(slot.outcome().state(), State.DONE, slot.status());
                    test.assertValueEqual(bot.getInventory().countItem(Items.COBBLESTONE), 0, "Bridge cost");
                    for (int i = 1; i <= 3; i++)
                        test.assertTrue(bot.level().getBlockState(lip.below().east(i)).is(Blocks.COBBLESTONE),
                                "Missing bridge block " + i);
                });
    }
}
