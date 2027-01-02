package dev.minebot;

import dev.minebot.OverheadTest.Viewer;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.MineBotCommand;
import dev.minebot.command.Envelope;
import dev.minebot.fixtures.EnglishCases;
import dev.minebot.model.IntentInput;
import dev.minebot.model.RetryFixture;
import dev.minebot.task.Step;
import dev.minebot.task.TaskSlot;
import dev.minebot.team.Dispatcher;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

public final class DelayedPlanTest {
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000170"));
    private static final String FOLLOW = """
            {"plans":{"b1":[{"action":"follow","target":"owner","count":0}]}}""";
    private static final String MINE = """
            {"plans":{"b1":[{"action":"mine_iron","target":"pointed","count":1}]}}""";
    private static final List<CompletableFuture<String>> attempts = new ArrayList<>();
    private static UUID issuer;
    private Viewer owner, guest;
    private SessionManager manager;
    private GameTestHelper test;
    private BlockPos ore;
    private TaskSlot slot;
    private String name = "MB-Delay";

    public static boolean enabled(UUID owner) { return issuer != null && issuer.equals(owner); }

    static List<CompletableFuture<String>> enroll(Viewer owner) {
        issuer = owner.player.getUUID();
        owner.fixture.defer(() -> { issuer = null; attempts.clear(); });
        return attempts;
    }

    public static CompletableFuture<String> submit(IntentInput input) {
        for (var name : input.roles().values())
            if (input.modelMessage().contains(name)) throw new AssertionError("Unmasked alias");
        if (attempts.stream().anyMatch(attempt -> !attempt.isDone()))
            return CompletableFuture.failedFuture(RetryFixture.busy());
        var result = new CompletableFuture<String>();
        attempts.add(result);
        return result;
    }

    /**
     * Exercise the 0.2 ticket API directly for its reservation, race and delivery regressions.
     * EnglishTripTest uses the live /minebot talk path.
     */
    static int ticketOrFixed(Viewer viewer, String tail) {
        var source = viewer.player;
        var owner = source.getUUID();
        var manager = MineBot.sessions(source.level().getServer()).orElseThrow();
        // These fixtures pair a selector with either an English ticket or a fixed action.
        int boundary = tail.indexOf(" {");
        var envelope = new Envelope(tail.substring(0, boundary), tail.substring(boundary + 2, tail.length() - 1));
        var words = envelope.message().split(" ", 2);
        String fixed = words[0] + " " + envelope.selector() + (words.length == 1 ? "" : " " + words[1]);
        if (envelope.message().matches("[a-z]+")) return MineBotCommand.dispatch(source, fixed);
        try {
            var ids = manager.registry().resolve(owner, envelope.selector());
            var input = Dispatcher.input(manager.registry(), owner, ids, envelope.message());
            if (input.requiresClarification()) return MineBotCommand.dispatch(source, fixed);
            var receipts = new ArrayList<String>();
            int holds = 0;
            boolean accepted = false;
            for (int i = 0; i < ids.size(); ++i) {
                var local = input.local("b" + (i + 1));
                if (local.isEmpty()) continue;
                holds++;
                var id = ids.get(i);
                var slot = manager.task(id).orElse(null);
                if (slot == null) {
                    receipts.add("Companion is offline.");
                    continue;
                }
                switch (local.get().action()) {
                    case "stop" -> manager.stop(owner, id);
                    case "wait" -> manager.waitHere(owner, id);
                }
                receipts.add(slot.status() + manager.requests().status(slot));
                accepted = true;
            }
            if (holds < ids.size()) {
                try {
                    var tickets = new Dispatcher(manager).dispatch(owner, ids, input);
                    tickets.keySet().forEach(id -> receipts.add(manager.registry().displayName(owner, id)
                            + " · " + manager.task(id).orElseThrow().status()));
                    accepted = true;
                } catch (IllegalArgumentException denied) {
                    receipts.add(denied.getMessage());
                }
            }
            source.sendSystemMessage(Component.literal(String.join("\n", receipts)));
            return accepted ? 1 : 0;
        } catch (IllegalArgumentException denied) {
            source.sendSystemMessage(Component.literal(denied.getMessage()));
            return 0;
        }
    }

    @GameTest(environment = "minebot-gametest:delayed", maxTicks = 400)
    public void delayedCommand(GameTestHelper test) throws ReflectiveOperationException {
        this.test = test;
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        var camp = test.absolutePos(new BlockPos(6, 54, 8)).immutable();
        ore = camp.south(3).west(2);
        for (var pos : BlockPos.betweenClosed(camp.offset(-6, -1, -4), camp.offset(6, -1, 6)))
            test.getLevel().setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
        owner = new Viewer(test, camp.west(2), "Commander");
        guest = new Viewer(test, camp.east(4), "Observer");
        var ownerId = owner.player.getUUID();
        enroll(owner);
        var world = server.getWorldPath(LevelResource.ROOT);
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var dir = Files.createDirectory(world.resolve("delayed-plan"));
                var level = world.toAbsolutePath().normalize().getFileName();
                var config = Files.writeString(dir.resolve("bots.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000170","name":"MB-Delay",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(level, ID.value(), ownerId, camp.getX(), camp.getY(), camp.getZ()));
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
        owner.fixture.whenActive(test, loaded, sessions -> {
            manager = sessions;
            owner.fixture.loadCourse(test, camp.offset(-6, 0, -4), camp.offset(6, 0, 6))
                    .thenExecuteAfter(1, () -> owner.fixture.joinActive(ID))
                    .thenWaitUntil(() -> test.assertTrue(manager.body(ID).isPresent(), "Joining"))
                    .thenExecuteAfter(3, this::exercise);
        });
    }

    private void command(String action, int expected) {
        var result = ticketOrFixed(owner, name + " {" + action + "}");
        test.assertValueEqual(result, expected, action + " -> " + owner.message);
    }

    private void rejectCompoundHolds() {
        var active = slot.active();
        var pending = slot.pending();
        int count = attempts.size();
        for (var order : List.of("come back and wait here", "come back and stop")) {
            command(order, 0);
            test.assertValueEqual(attempts.size(), count, "Submitted an unsupported hold");
            test.assertValueEqual(slot.active(), active, "Interrupted current work");
            test.assertValueEqual(slot.pending(), pending, "Lost pending order");
            test.assertFalse(attempts.getLast().isCancelled(), "Cancelled the original request");
        }
    }

    /** A local refusal must not spend an order, cancel a pending follow or reach the transport. */
    private void refusedReplacements() {
        var before = manager.stats().snapshot();
        owner.player.setXRot(-85);
        rejectWhileFollowing("mine iron 3", "bridge 1", "Mine three iron ore.", "Build a one-block bridge.");
        test.getLevel().setBlockAndUpdate(ore, Blocks.IRON_ORE.defaultBlockState());
        owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
        rejectWhileFollowing(EnglishCases.ORDER);
        test.assertTrue(owner.message.contains("1") && owner.message.contains("3"), owner.message);
        rejectWhileFollowing("Give me the drops.", "Come back and give me the drops.");
        var lip = ore.north(5).below();
        owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(lip));
        rejectWhileFollowing("Preview a one-block bridge.", "bridge 2");
        test.getLevel().removeBlock(lip.north(), false);
        test.getLevel().setBlockAndUpdate(lip, Blocks.GLASS.defaultBlockState());
        rejectWhileFollowing("Make a one-block bridge.", "bridge 1");
        test.getLevel().setBlockAndUpdate(lip, Blocks.STONE.defaultBlockState());
        test.getLevel().setBlockAndUpdate(lip.north(), Blocks.STONE.defaultBlockState());
        var after = manager.stats().snapshot();
        test.assertValueEqual(after.requests(), before.requests(), "Rejected orders counted as requests");
        test.assertValueEqual(after.orders(), before.orders(), "Tentative orders billed");
    }

    private void rejectWhileFollowing(String... actions) {
        var pending = slot.pending();
        int calls = attempts.size();
        for (var action : actions) {
            command(action, 0);
            test.assertValueEqual(slot.pending(), pending, "Lost follow after " + action);
            test.assertValueEqual(attempts.size(), calls, "Unexpected submission for " + action);
            test.assertFalse(attempts.getLast().isDone(), "Interrupted transport after " + action);
        }
    }

    private void interruptRiskyOrders() {
        owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
        command("Mine three iron ore.", 1);
        var old = slot.pending().orElseThrow();
        rejectCompoundHolds();
        command(EnglishCases.ORDER, 0);
        test.assertTrue(attempts.getLast().isCancelled() && owner.message.contains("stopped"), owner.message);
        manager.requests().finish(old.requestId(), MINE.replace("\"count\":1", "\"count\":3"));
        test.assertTrue(slot.pending().isEmpty() && slot.plan().isEmpty(), "Revived unsafe pending order");
        command("mine iron 3", 1);
        test.assertTrue(owner.message.contains("up to 1"), owner.message);
        manager.runner().tick(ID);
        test.assertTrue(slot.pause().isPresent(), "Missing tool did not pause mining");
        command("Give me the drops.", 0);
        test.assertTrue(slot.pause().isEmpty() && slot.active().isEmpty() && owner.message.contains("stopped"),
                "Kept a paused mine " + owner.message);
        command("resume", 0);
        command("Mine three iron ore.", 1);
        var ticket = slot.pending().orElseThrow();
        owner.player.setXRot(-85);
        attempts.getLast().complete(MINE.replace("\"count\":1", "\"count\":3"));
        manager.requests().tick();
        test.assertTrue(slot.isCurrent(ticket) && owner.message.contains("up to 1"), owner.message);
        command("bridge 1", 0);
        test.assertTrue(slot.isCurrent(ticket), "Invalid preview displaced the live ticket");
        command("stop", 1);
        test.assertTrue(slot.active().isEmpty() && slot.held(), "Stop did not invalidate the live ticket");
    }

    private void exercise() {
        slot = manager.task(ID).orElseThrow();
        test.assertValueEqual(MineBotCommand.dispatch(guest.player, name + " {Please follow me.}"), 0, "Wrong issuer");
        test.assertValueEqual(MineBotCommand.dispatch(owner.player, name + " {Please follow me.}"), 0, "Legacy migration");
        test.assertTrue(owner.message.contains("/minebot help") && !owner.message.contains("Please follow me."), owner.message);
        for (String invalid : List.of("mine iron 99", "follow typo", "Don't stop", "Stop after mining"))
            command(invalid, 0);
        command("wait", 1);
        test.assertTrue(attempts.isEmpty(), "Invalid or local command sent");
        int messages = guest.messages;
        command("MB-Delay, please follow me.", 1);
        test.assertTrue(owner.message.toLowerCase().contains("pending"), owner.message);
        test.assertValueEqual(guest.messages, messages, "Public receipt");
        var original = slot.pending().orElseThrow();
        refusedReplacements();
        command("rename Rivet", 1);
        owner.fixture.awaitProfiles();
        name = "Rivet";
        command("Why did you stop?", 1);
        test.assertTrue(owner.message.contains("waiting"), owner.message);
        command("status", 1);
        test.assertTrue(owner.message.contains("pending") && owner.message.contains("0s"), owner.message);
        test.assertValueEqual(slot.pending().orElseThrow(), original, "Query cancelled command");
        test.assertValueEqual(attempts.size(), 1, "Extra submission");
        attempts.getFirst().complete(FOLLOW);
        test.assertTrue(slot.active().isEmpty(), "Executed in callback");
        test.startSequence().thenExecuteAfter(2, () -> {
            test.assertTrue(slot.isCurrent(original), slot.status());
            test.assertValueEqual(slot.plan(), List.of(new Step("follow", "owner", 0)), "Follow not installed");
            test.getLevel().setBlockAndUpdate(ore, Blocks.IRON_ORE.defaultBlockState());
            owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
            command("mine the iron block I'm pointing at.", 1);
            test.assertTrue(slot.isCurrent(original) && slot.pending().isPresent(), slot.status());
            rejectCompoundHolds();
            command("status", 1);
            test.assertTrue(owner.message.contains("Following") && owner.message.contains("pending"), owner.message);
            test.getLevel().setBlockAndUpdate(ore, Blocks.AIR.defaultBlockState());
            test.getLevel().setBlockAndUpdate(ore, Blocks.IRON_ORE.defaultBlockState());
            attempts.getLast().complete(MINE);
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(slot.isCurrent(original) && slot.pending().isEmpty(), "Reauthorized changed ore");
            command("status", 1);
            test.assertTrue(owner.message.contains("target") && owner.message.contains("Following"), owner.message);
            var inventory = manager.body(ID).orElseThrow().getInventory();
            inventory.setItem(0, new ItemStack(Items.STONE_PICKAXE));
            inventory.setItem(1, new ItemStack(Items.COBBLESTONE));
            var lip = ore.north(5).below();
            test.getLevel().removeBlock(lip.north(), false);
            owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(lip));
            command("Build a one-block bridge.", 1);
            guest.player.snapTo(Vec3.atBottomCenterOf(lip.north()), 0, 0);
        }).thenExecuteAfter(2, () -> {
            guest.player.snapTo(Vec3.atBottomCenterOf(ore.east(5)), 0, 0);
        }).thenExecuteAfter(2, () -> {
            attempts.getLast().complete(MINE.replace("mine_iron", "bridge_preview"));
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(slot.isCurrent(original) && slot.pending().isEmpty(),
                    "Revived a temporarily occupied bridge " + slot.status());
            command("confirm", 0);
            command("Build a one-block bridge.", 1);
            guest.player.snapTo(Vec3.atBottomCenterOf(ore.north(6)), 0, 0);
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(slot.pending().isEmpty(), "Retained a bridge through an occupied walkway");
            guest.player.snapTo(Vec3.atBottomCenterOf(ore.north(6).below()), 0, 0);
            command("Build a one-block bridge.", 1);
            guest.player.snapTo(Vec3.atBottomCenterOf(ore.east(5)), 0, 0);
        }).thenExecuteAfter(2, () -> {
            attempts.getLast().complete(MINE.replace("mine_iron", "bridge_preview"));
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(slot.isCurrent(original) && slot.pending().isEmpty(),
                    "Reauthorized a bridge occupied at issue " + slot.status());
            command("confirm", 0);
            owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
            command("mine the iron block I'm pointing at.", 1);
            guest.player.snapTo(Vec3.atBottomCenterOf(ore.above()), 0, 0);
        }).thenExecuteAfter(2, () -> {
            guest.player.snapTo(Vec3.atBottomCenterOf(ore.east(5)), 0, 0);
        }).thenExecuteAfter(2, () -> {
            attempts.getLast().complete(MINE);
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(slot.isCurrent(original) && slot.pending().isEmpty(),
                    "Revived a temporarily occupied ore " + slot.status());
            test.assertTrue(test.getLevel().getBlockState(ore).is(Blocks.IRON_ORE), "Dug the occupied ore");
            command("mine the iron block I'm pointing at.", 1);
            test.getLevel().setBlockAndUpdate(ore.below(), Blocks.POINTED_DRIPSTONE.defaultBlockState()
                    .setValue(BlockStateProperties.VERTICAL_DIRECTION, Direction.DOWN));
        }).thenExecuteAfter(2, () -> {
            test.getLevel().setBlockAndUpdate(ore.below(), Blocks.STONE.defaultBlockState());
            test.assertTrue(slot.isCurrent(original) && slot.pending().isEmpty() && attempts.getLast().isCancelled(),
                    "Kept an order after a spike was attached to the ore during inference");
            command("mine the iron block I'm pointing at.", 1);
            owner.player.setYRot(180);
            guest.player.snapTo(Vec3.atBottomCenterOf(ore.east(2)), 0, 0);
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(attempts.getLast().complete(MINE), "Unrelated movement cancelled work");
        }).thenExecuteAfter(2, () -> {
            test.assertValueEqual(slot.plan(), List.of(new Step("mine_iron", "pointed", 1)), slot.status());
            owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
            command("mine iron 1", 1);
            rejectCompoundHolds();
            command("Why can't you get through?", 1);
            test.assertTrue(slot.active().isPresent() && owner.message.contains("mine_iron"), owner.message);
            command("Please follow me.", 1);
            test.assertTrue(slot.active().isEmpty() && slot.pending().isPresent(), "Continued mining");
            var old = attempts.getLast();
            command("come back to me", 1);
            test.assertTrue(old.isCancelled(), "Transport retained");
            attempts.getLast().complete(FOLLOW.replace("follow", "return_to_owner"));
            command("stop", 1);
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(slot.active().isEmpty() && slot.pending().isEmpty(), "Stopped work revived");
            command("Please follow me.", 1);
            int count = attempts.size();
            command("Please stop now.", 1);
            test.assertTrue(attempts.getLast().isCancelled() && attempts.size() == count, "Stop was queued");
            manager.body(ID).orElseThrow().getInventory().clearContent();
            interruptRiskyOrders();
            command("Please follow me.", 1);
            command("leave", 1);
            test.assertTrue(attempts.getLast().isCancelled(), "Left request live on logout");
        }).thenSucceed();
    }
}
