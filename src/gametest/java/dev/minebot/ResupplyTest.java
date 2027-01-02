package dev.minebot;

import dev.minebot.OverheadTest.Viewer;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.MineBotCommand;
import dev.minebot.survival.Needs;
import dev.minebot.task.Outcome.State;
import dev.minebot.task.Step;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;

public final class ResupplyTest {
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000080"));

    @GameTest(environment = "minebot-gametest:resupply", maxTicks = 400)
    public void privateAlertsAndOwnerResume(GameTestHelper test) throws ReflectiveOperationException {
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        for (int x = 0; x <= 4; x++)
            for (int z = 1; z <= 3; z++) test.setBlock(x, 0, z, Blocks.STONE);
        var camp = test.absolutePos(new BlockPos(2, 1, 2));
        var owner = new Viewer(test, camp.west(2), "Supplier");
        var visitor = new Viewer(test, camp.east(2), "Other");
        var ownerId = owner.player.getUUID();
        var world = server.getWorldPath(LevelResource.ROOT);
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var config = Files.writeString(world.resolve("resupply-test.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000080","name":"MB-Pack",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(world.toAbsolutePath().normalize().getFileName(), ID.value(),
                                ownerId, camp.getX(), camp.getY(), camp.getZ()));
                return SessionFixture.prepareSession(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        owner.fixture.whenActive(test, loaded, manager -> {
            owner.fixture.joinActive(ID);
            test.startSequence().thenWaitUntil(() -> test.assertTrue(manager.body(ID).isPresent(), "Joining"))
                    .thenExecuteAfter(5, () -> exercise(test, manager, owner, visitor));
        });
    }

    private static void exercise(GameTestHelper test, SessionManager manager, Viewer owner, Viewer visitor) {
        var bot = manager.body(ID).orElseThrow();
        bot.setHealth(6.1F);
        bot.getFoodData().setFoodLevel(6);
        var tool = new ItemStack(Items.IRON_PICKAXE);
        tool.setDamageValue(225);
        bot.getInventory().setSelectedItem(tool);
        bot.getInventory().setItem(1, new ItemStack(Items.BREAD));
        bot.getInventory().setItem(2, new ItemStack(Items.STONE_PICKAXE));
        // Ignore vanilla's translated advancement notices for acquiring a pickaxe.
        int before = owner.literals.size(), other = visitor.literals.size();
        test.startSequence().thenExecuteAfter(6, () -> {
            test.assertValueEqual(owner.literals.size(), before, "Ignored food or spare pickaxe");
            bot.setHealth(6);
            for (int i = 1; i < 36; i++) bot.getInventory().setItem(i, new ItemStack(Items.DIRT, 64));
        }).thenExecuteAfter(10, () -> {
            test.assertValueEqual(owner.literals.size() - before, 1, "Expected one merged owner request");
            for (var word : new String[]{"MB-Pack", "health", "food", "pickaxe", "inventory"})
                test.assertTrue(owner.literals.getLast().contains(word), "Missing " + word + " in " + owner.literals);
            test.assertValueEqual(visitor.literals.size(), other, "Leaked requests");
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Pack"), 0, "Idle resumed");
            bot.setHealth(13.700001F);
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "bot status MB-Pack"), 1, "Status");
            var status = owner.message.toLowerCase(java.util.Locale.ROOT);
            test.assertTrue(status.contains("13.7/20") && status.contains("idle")
                    && status.indexOf("idle") == status.lastIndexOf("idle"), "Bad status " + status);
            bridge(test, manager, owner, visitor);
        });
    }

    private static void bridge(GameTestHelper test, SessionManager manager, Viewer owner, Viewer visitor) {
        var inv = manager.body(ID).orElseThrow().getInventory();
        inv.clearContent();
        inv.setItem(0, new ItemStack(Items.COBBLESTONE, 2));
        visitor.player.getInventory().setItem(0, new ItemStack(Items.COBBLESTONE, 3));
        var slot = manager.task(ID).orElseThrow();
        var ticket = slot.begin(UUID.randomUUID());
        test.assertTrue(slot.accept(ticket, List.of(new Step("bridge", "original", 5))), "Setup bridge");
        test.assertTrue(manager.pauseForSupplies(ticket, 0, () -> true, () -> 0), "Missing cobblestone");
        int other = visitor.literals.size();
        test.startSequence().thenExecuteAfter(6, () -> {
            test.assertTrue(owner.literals.getLast().contains("3 more cobblestone"), "Wrong inventory");
            test.assertValueEqual(visitor.literals.size(), other, "Leaked task request");
            inv.setItem(1, new ItemStack(Items.COBBLESTONE, 2));
        }).thenExecuteAfter(6, () -> {
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "bot status MB-Pack"), 1, "Blocked status");
            test.assertTrue(owner.message.contains("1 more cobblestone") && owner.message.contains("0/5"),
                    "Partial supply status " + owner.message);
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Pack"), 0, "Partial resumed");
            inv.setItem(1, new ItemStack(Items.COBBLESTONE, 3));
            checkReady(test, manager, owner, visitor);
        });
    }

    private static void checkReady(GameTestHelper test, SessionManager manager, Viewer owner, Viewer visitor) {
        var slot = manager.task(ID).orElseThrow();
        var inv = manager.body(ID).orElseThrow().getInventory();
        int before = owner.literals.size(), other = visitor.literals.size();
        test.startSequence().thenExecuteAfter(12, () -> {
            test.assertValueEqual(owner.literals.size() - before, 1, "Expected one Ready prompt");
            test.assertTrue(owner.literals.getLast().contains("/minebot command resume MB-Pack"), "Wrong alias");
            test.assertValueEqual(visitor.literals.size(), other, "Leaked Ready prompt");
            test.assertTrue(visitor.text.endsWith("Ready"), "Expected Ready, got " + visitor.text);
            test.assertValueEqual(slot.outcome().state(), State.BLOCKED, "Auto-started");
            test.assertValueEqual(MineBotCommand.dispatch(visitor.player, "command resume MB-Pack"), 0, "Wrong owner");
            inv.setItem(1, ItemStack.EMPTY);
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Pack"), 0, "Stale Ready");
            inv.setItem(1, new ItemStack(Items.COBBLESTONE, 3));
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Pack"), 1, "Cannot resume");
            test.assertValueEqual(slot.outcome().state(), State.AWAIT_CONFIRM, "Skipped bridge preview");
            var ticket = slot.begin(UUID.randomUUID());
            test.assertTrue(slot.accept(ticket, List.of(new Step("mine_iron", "ore", 3))), "Setup mining");
            inv.setItem(0, new ItemStack(Items.STONE_PICKAXE));
            for (int i = 1; i < 36; i++) inv.setItem(i, new ItemStack(Items.DIRT, 64));
            test.assertTrue(manager.pauseForSupplies(ticket, 1, () -> true, () -> 0), "Ignored full inventory");
            checkRepeatedReady(test, manager, owner, visitor);
        });
    }

    private static void checkRepeatedReady(GameTestHelper test, SessionManager manager, Viewer owner, Viewer visitor) {
        var slot = manager.task(ID).orElseThrow();
        var inv = manager.body(ID).orElseThrow().getInventory();
        int before = owner.literals.size(), other = visitor.literals.size();
        // Space was already requested while idle. The first refill still merits a Ready prompt.
        test.startSequence().thenExecuteAfter(6, () -> {
            test.assertValueEqual(owner.literals.size(), before, "Repeated space request during cooldown");
            inv.setItem(1, ItemStack.EMPTY);
        }).thenExecuteAfter(6, () -> {
            test.assertValueEqual(owner.literals.size() - before, 1, "Missing first mining Ready");
            test.assertTrue(owner.literals.getLast().contains("/minebot command resume MB-Pack"), "Missing resume prompt");
            inv.setItem(0, new ItemStack(Items.WOODEN_PICKAXE));
        }).thenExecuteAfter(6, () -> {
            test.assertValueEqual(owner.literals.size() - before, 2, "Expected new mining request");
            test.assertTrue(owner.literals.getLast().contains("stone pickaxe"), "Missing tool request");
            inv.setItem(0, new ItemStack(Items.STONE_PICKAXE));
        }).thenExecuteAfter(12, () -> {
            test.assertTrue(visitor.text.endsWith("Ready"), "Missing second overhead Ready");
            test.assertValueEqual(owner.literals.size() - before, 3, "Expected one more private Ready");
            test.assertTrue(owner.literals.getLast().contains("/minebot command resume MB-Pack"), "Missing second resume prompt");
            inv.setItem(0, ItemStack.EMPTY);
        }).thenExecuteAfter(6, () -> {
            inv.setItem(0, new ItemStack(Items.STONE_PICKAXE));
        }).thenExecuteAfter(6, () -> {
            test.assertValueEqual(owner.literals.size() - before, 3, "Repeated prompt during cooldown");
            test.assertValueEqual(visitor.literals.size(), other, "Leaked mining prompts");
            test.assertValueEqual(slot.outcome().state(), State.BLOCKED, "Mining auto-started");
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Pack"), 1, "Stone pick refused");
            test.assertValueEqual(slot.outcome().completed(), 1, "Progress lost");
            test.assertValueEqual(slot.outcome().state(), State.RUNNING, "Did not resume");
            verifyCapacityAndDelivery(test, manager, owner);
        });
    }

    private static void verifyCapacityAndDelivery(GameTestHelper test, SessionManager manager, Viewer owner) {
        var slot = manager.task(ID).orElseThrow();
        var inv = manager.body(ID).orElseThrow().getInventory();
        for (int i = 1; i < 36; i++) inv.setItem(i, new ItemStack(Items.DIRT, 64));
        var mining = slot.active().orElseThrow();
        test.assertTrue(manager.pauseForSupplies(mining, 1, () -> true, () -> 0), "Mined into full inventory");
        inv.setItem(1, new ItemStack(Items.RAW_IRON, 63));
        test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Pack"), 1, "Ignored merge space");
        var delivery = slot.begin(UUID.randomUUID());
        var earned = new AtomicInteger(1);
        test.assertTrue(slot.accept(delivery, List.of(new Step("deliver", "owner", 4))), "Setup delivery");
        test.assertTrue(manager.pauseForSupplies(delivery, 1, () -> true, earned::get), "Used old stock");
        test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Pack"), 0, "Counted unearned iron");
        earned.set(3);
        inv.setItem(1, new ItemStack(Items.RAW_IRON, 2));
        test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Pack"), 0, "Counted absent iron");
        inv.setItem(1, new ItemStack(Items.RAW_IRON, 3));
        test.startSequence().thenExecuteAfter(6, () -> {
            test.assertValueEqual(manager.notice(ID), Needs.Notice.READY, "Delivery not ready");
            manager.stop(owner.player.getUUID(), ID);
            test.assertValueEqual(manager.notice(ID), Needs.Notice.NONE, "Stale notice after stop");
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Pack"), 0, "Resumed after stop");
            var next = slot.begin(UUID.randomUUID());
            test.assertTrue(slot.accept(next, List.of(new Step("bridge", "original", 5))), "Setup second bridge");
            test.assertTrue(manager.pauseForSupplies(next, 1, () -> true, () -> 0), "Second bridge not paused");
            inv.setItem(1, new ItemStack(Items.COBBLESTONE, 4));
        }).thenExecuteAfter(6, () -> {
            test.assertValueEqual(manager.notice(ID), Needs.Notice.READY, "Second bridge not ready");
            manager.onTransition(owner.player, "changed dimension");
            test.assertValueEqual(manager.notice(ID), Needs.Notice.NONE, "Stale transition notice");
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "command resume MB-Pack"), 0, "Stale session");
            var fresh = manager.task(ID).orElseThrow();
            var ticket = fresh.begin(UUID.randomUUID());
            test.assertTrue(fresh.accept(ticket, List.of(new Step("bridge", "original", 5))), "Setup logout");
            test.assertTrue(manager.pauseForSupplies(ticket, 0, () -> true, () -> 0), "Logout not paused");
            var pause = fresh.pause().orElseThrow();
            manager.leave(ID);
            test.assertTrue(!pause.resume(owner.player.getUUID(), ticket), "Resumed after logout");
        }).thenSucceed();
    }
}
