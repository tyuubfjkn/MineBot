package dev.minebot;

import dev.minebot.OverheadTest.Viewer;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.AiCommand;
import dev.minebot.command.Envelope;
import dev.minebot.model.RetryFixture;
import dev.minebot.task.Step;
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
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

public final class TeamTest {
    private static final BotId MINER = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000211"));
    private static final BotId NOVA = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000212"));
    private static final String ORDER = " {TeamMiner, mine the iron block I'm pointing at. TeamNova, follow me.}";
    private static final String PLAN = """
            {"plans":{"b1":[{"action":"follow","target":"owner","count":0}],
                      "b2":[{"action":"mine_iron","target":"pointed","count":1}]}}""";
    private Viewer owner;
    private GameTestHelper test;

    @GameTest(environment = "minebot-gametest:team", maxTicks = 400)
    public void stopOneKeepOther(GameTestHelper test) throws ReflectiveOperationException {
        this.test = test;
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        var camp = test.absolutePos(new BlockPos(6, 60, 8)).immutable();
        var ore = camp.west(2).south(3);
        for (var pos : BlockPos.betweenClosed(camp.offset(-6, -1, -4), camp.offset(6, -1, 6)))
            test.getLevel().setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
        test.getLevel().setBlockAndUpdate(ore, Blocks.IRON_ORE.defaultBlockState());
        owner = new Viewer(test, camp.west(2), "TeamLeader");
        var guest = new Viewer(test, camp.east(5), "TeamGuest");
        var ownerId = owner.player.getUUID();
        var world = server.getWorldPath(LevelResource.ROOT);
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var dir = Files.createDirectory(world.resolve("team"));
                var level = world.toAbsolutePath().normalize().getFileName();
                var config = Files.writeString(dir.resolve("bots.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000211","name":"MB-Team",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}},
                         {"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000212","name":"MB-Nova",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(level, MINER.value(), ownerId, camp.getX(), camp.getY(), camp.getZ(),
                                level, NOVA.value(), ownerId, camp.getX() + 2, camp.getY(), camp.getZ()));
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
                owner.fixture.loadCourse(test, camp.offset(-6, 0, -4), camp.offset(6, 0, 6))
                        .thenExecuteAfter(1, () -> {
                            sessions.registry().setLimit(ownerId, 2).toCompletableFuture().join();
                            owner.fixture.joinActive(MINER);
                        })
                        .thenWaitUntil(() -> test.assertTrue(sessions.body(MINER).isPresent(), "Joining TeamMiner"))
                        .thenExecute(() -> {
                            owner.fixture.joinActive(NOVA);
                            command("all {stop}", 1);
                        })
                        .thenWaitUntil(() -> test.assertTrue(sessions.body(NOVA).isPresent(), "Joining TeamNova"))
                        .thenExecuteAfter(3, () -> fixedOrders(sessions, guest, ore)));
    }

    private void fixedOrders(SessionManager sessions, Viewer guest, BlockPos ore) {
        var level = test.getLevel();
        var lead = sessions.body(MINER).orElseThrow();
        var mate = sessions.body(NOVA).orElseThrow();
        var home = guest.player.position();
        var first = sessions.task(MINER).orElseThrow();
        var second = sessions.task(NOVA).orElseThrow();
        var leadPick = new ItemStack(Items.STONE_PICKAXE);
        var matePick = new ItemStack(Items.STONE_PICKAXE);
        lead.getInventory().setSelectedItem(leadPick);
        mate.getInventory().setSelectedItem(matePick);
        level.setBlockAndUpdate(ore.east(), Blocks.IRON_ORE.defaultBlockState());
        var failures = new ArrayList<String>();
        owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
        guest.player.snapTo(Vec3.atBottomCenterOf(ore.above()), 0, 0);
        command("MB-Team {mine iron 1}", 1);
        owner.literals.clear();
        guest.player.snapTo(home, 0, 0);
        test.startSequence().thenExecuteAfter(2, () -> {
            if (first.active().isPresent() || owner.literals.size() != 1 || !owner.literals.getFirst().contains("footing"))
                failures.add("single issuance " + first.status() + " " + owner.literals);
            command("all {stop}", 1);
            guest.player.snapTo(Vec3.atBottomCenterOf(ore.east().above()), 0, 0);
            command("MB-Team,MB-Nova {mine iron 2}", 1);
            owner.literals.clear();
            guest.player.snapTo(home, 0, 0);
        }).thenExecuteAfter(2, () -> {
            if (first.active().isEmpty() || second.active().isPresent() || owner.literals.size() != 1
                    || !owner.literals.getFirst().contains("MB-Nova") || !owner.literals.getFirst().contains("footing"))
                failures.add("assigned shares " + first.status() + ", " + second.status() + " " + owner.literals);
            command("all {stop}", 1);
        }).thenExecuteAfter(12, () -> {
            command("MB-Team {mine iron 2}", 1);
        }).thenWaitUntil(() -> test.assertTrue(GameTestApi.isSwinging(lead), first.status()))
                .thenExecute(() -> {
                    owner.literals.clear();
                    guest.literals.clear();
                    guest.player.snapTo(Vec3.atBottomCenterOf(ore.east().above()), 0, 0);
                }).thenExecuteAfter(2, () -> {
                    guest.player.snapTo(home, 0, 0);
                    if (first.active().isPresent() || owner.literals.size() != 1
                            || !owner.literals.getFirst().contains("Mined 0 of 2")
                            || !owner.literals.getFirst().contains("Collected 0"))
                        failures.add("later ore " + owner.literals);
                    if (guest.literals.size() != 1 || !guest.literals.getFirst().contains("footing")
                            || guest.literals.getFirst().contains("Mined"))
                        failures.add("visitor warning " + guest.literals);
                }).thenExecuteAfter(45, () -> {
                    test.assertTrue(failures.isEmpty(), "Fixed orders " + failures);
                    test.assertTrue(first.active().isEmpty() && second.active().isEmpty()
                            && level.getBlockState(ore).is(Blocks.IRON_ORE) && level.getBlockState(ore.east()).is(Blocks.IRON_ORE)
                            && leadPick.getDamageValue() == 0 && matePick.getDamageValue() == 0
                            && lead.getInventory().countItem(Items.RAW_IRON) + mate.getInventory().countItem(Items.RAW_IRON) == 0
                            && sessions.reservations().size() == 0, "Revived a revoked mining order");
                    level.removeBlock(ore.east(), false);
                    command("all {stop}", 1);
                    exercise(sessions, guest, ore);
                });
    }

    private void command(String order, int expected) {
        test.assertValueEqual(DelayedPlanTest.ticketOrFixed(owner, order), expected, order + " -> " + owner.message);
    }

    private void exercise(SessionManager sessions, Viewer guest, BlockPos ore) {
        var attempts = DelayedPlanTest.enroll(owner);
        var miner = sessions.task(MINER).orElseThrow();
        var nova = sessions.task(NOVA).orElseThrow();
        test.assertTrue(nova.held() && miner.held(), "Stop missed a joining companion");
        command("MB-Team {rename TeamMiner}", 1);
        command("MB-Nova {rename TeamNova}", 1);
        owner.fixture.awaitProfiles();
        owner.player.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(ore));
        int messages = guest.messages;
        command("TeamNova,TeamMiner,teamnova" + ORDER, 1);
        var ticket = nova.pending().orElseThrow();
        test.assertValueEqual(ticket.requestId(), miner.pending().orElseThrow().requestId(), "Split request");
        test.assertTrue(owner.message.contains("pending") && owner.message.contains("TeamNova")
                && owner.message.contains("TeamMiner"), owner.message);
        for (var invalid : List.of("TeamMiner,Unknown {stop}", "TeamNova,,TeamMiner {stop}", "all {rename Same}",
                "all {skin reset}", "TeamNova,TeamMiner {confirm}", "TeamNova,TeamMiner {resetname}", "all {mine iron 9}",
                "all {bridge 6}", "all {Mine two blocks from this iron vein.}", "TeamNova" + ORDER,
                "all {TeamMiner, mine the iron block I'm pointing at. TeamNova, mine the iron block I'm pointing at.}"))
            command(invalid, 0);
        test.assertValueEqual(nova.pending().orElseThrow(), ticket, "Lost TeamNova order");
        test.assertTrue(miner.pending().isPresent(), "Lost TeamMiner order");
        command("TeamNova {bridge 1}", 0);
        test.assertTrue(nova.pending().filter(ticket::equals).isPresent(), "Lost unaffected role");
        command("TeamMiner {stop}", 1);
        // Nova still occupies the only model slot. A new order for Miner must fail in this call.
        command("TeamMiner {follow}", 1);
        var running = miner.active().orElseThrow();
        int received = owner.messages;
        command("TeamMiner {come back to me}", 0);
        test.assertTrue(owner.message.contains("Service busy.") && !owner.message.contains("pending"), owner.message);
        test.assertTrue(miner.isCurrent(running) && miner.pending().isEmpty(), miner.status());
        test.assertValueEqual(nova.pending().orElseThrow(), ticket, "Busy admission displaced Nova");
        sessions.requests().tick();
        test.assertValueEqual(owner.messages, received + 1, "Duplicate busy receipt");
        command("TeamMiner {stop}", 1);
        test.assertValueEqual(attempts.size(), 1, "Extra submissions");
        test.assertTrue(attempts.getFirst().complete(PLAN), "Cancelled both roles");
        test.startSequence().thenExecuteAfter(2, () -> {
            sessions.requests().finish(ticket.requestId(), PLAN);
            test.assertTrue(miner.held() && miner.active().isEmpty(), "Miner revived");
            test.assertTrue(nova.isCurrent(ticket), nova.status());
            test.assertValueEqual(nova.plan(), List.of(new Step("follow", "owner", 0)), "Swapped roles");
            command("all {follow}", 1);
            test.assertTrue(miner.active().isPresent() && nova.active().isPresent(), "Skipped fixed action");
            command("TeamMiner {stop}", 1);
            test.assertTrue(nova.active().isPresent(), "Stopped both while executing");
            command("all {Please follow me.}", 1);
            test.assertValueEqual(attempts.size(), 2, "Wrong number of requests");
            command("all {stop}", 1);
            test.assertTrue(attempts.getLast().isCancelled(), "Transport still live");
            test.assertTrue(miner.held() && nova.held(), "Missed all stop");
            command("TeamNova,TeamMiner {follow}", 1);
            command("all {TeamMiner, give me the drops. TeamNova, wait here.}", 1);
            test.assertTrue(nova.held() && miner.active().isPresent(), "Failed target swallowed wait");
            command("all {TeamNova, follow me. TeamMiner, stop now.}", 1);
            test.assertTrue(miner.held() && miner.pending().isEmpty(), "Deferred an immediate stop");
            test.assertTrue(nova.pending().isPresent() && attempts.size() == 3, "Lost independent order");
            attempts.getLast().complete("""
                    {"plans":{"b1":[{"action":"stop","target":"self","count":0}],
                              "b2":[{"action":"follow","target":"owner","count":0}]}}""");
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(miner.held() && nova.pending().isEmpty() && nova.active().isPresent(),
                    "Mixed local and pending roles");
            test.assertValueEqual(guest.messages, messages, "Private command leaked");
            command("all {stop now}", 1);
            test.assertTrue(miner.held() && nova.held(), "Natural group stop");
            test.assertValueEqual(attempts.size(), 3, "Local orders billed");
            command("TeamNova,TeamMiner" + ORDER, 1);
            guest.player.snapTo(Vec3.atBottomCenterOf(ore.north()), 0, 0);
        }).thenExecuteAfter(2, () -> {
            guest.player.snapTo(Vec3.atBottomCenterOf(ore.east(5)), 0, 0);
            attempts.getLast().completeExceptionally(RetryFixture.disconnected());
        }).thenExecuteAfter(2, () -> {
            test.assertValueEqual(attempts.size(), 5, "Lost retry for unaffected teammate");
            test.assertTrue(miner.pending().isEmpty() && nova.pending().isPresent(), "Retried a blocked mining ray");
            attempts.getLast().complete(PLAN);
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(miner.active().isEmpty() && nova.active().isPresent(), "Revived blocked role on retry");
            test.assertValueEqual(nova.plan(), List.of(new Step("follow", "owner", 0)), "Lost valid follow");
            command("all {stop}", 1);
            guest.player.snapTo(Vec3.atBottomCenterOf(ore.above()), 0, 0);
            command("TeamNova,TeamMiner" + ORDER, 1);
            // Vacate before the next monitor tick. No block or inventory changes mark this visit.
            guest.player.snapTo(Vec3.atBottomCenterOf(ore.east(5)), 0, 0);
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(attempts.getLast().complete(PLAN), "Cancelled the unaffected follow");
        }).thenExecuteAfter(2, () -> {
            test.assertTrue(miner.active().isEmpty() && miner.pending().isEmpty(),
                    "Reauthorized ore occupied at issue " + miner.status());
            test.assertValueEqual(nova.plan(), List.of(new Step("follow", "owner", 0)), "Lost shared follow");
            var direct = new Dispatcher(sessions).dispatch(owner.player.getUUID(),
                    new Envelope("TeamNova,TeamMiner,teamnova", "Please follow me."));
            test.assertValueEqual(List.copyOf(direct.keySet()), List.of(NOVA, MINER), "Recipient order");
            test.assertValueEqual(attempts.size(), 7, "Split or duplicated group order");
            var active = nova.active();
            owner.player.setXRot(-85);
            for (var order : List.of("TeamNova,TeamMiner" + ORDER, "all {mine iron 2}",
                    "all {TeamMiner, give me the drops. TeamNova, follow me.}")) {
                command(order, 0);
                test.assertValueEqual(nova.active(), active, "Lost running follow");
                test.assertTrue(nova.pending().filter(direct.get(NOVA)::equals).isPresent()
                        && miner.pending().filter(direct.get(MINER)::equals).isPresent(),
                        "Lost shared follow after " + order);
            }
            test.assertValueEqual(attempts.size(), 7, "Billed failed group");
            command("all {leave}", 1);
            test.assertTrue(sessions.body(MINER).isEmpty() && sessions.body(NOVA).isEmpty(), "Missed leave");
            test.assertTrue(attempts.getLast().isCancelled(), "Shared request survived logout");
            owner.fixture.joinActive(NOVA);
        }).thenWaitUntil(() -> test.assertTrue(sessions.body(NOVA).isPresent(), "Rejoining")).thenExecuteAfter(3, () -> {
            var current = sessions.task(NOVA).orElseThrow();
            command("TeamNova {follow}", 1);
            var active = current.active();
            command("TeamNova,TeamMiner {Please follow me.}", 0);
            command("TeamMiner,TeamNova {TeamMiner, why did you stop? TeamNova, follow me.}", 0);
            test.assertValueEqual(current.active(), active, "Offline role interrupted a valid order");
            test.assertTrue(current.pending().isEmpty(), "Partial network order");
            command("TeamMiner,TeamNova {TeamMiner, why did you stop? TeamNova, stop now.}", 1);
            test.assertTrue(current.held() && current.active().isEmpty(), "Offline query swallowed Nova stop");
            test.assertTrue(owner.message.contains("offline") && owner.message.contains("stopped"), owner.message);
            command("TeamNova {follow}", 1);
            command("TeamMiner,TeamNova {TeamMiner, follow me. TeamNova, stop now.}", 1);
            test.assertTrue(current.held() && current.active().isEmpty(), "Offline model role swallowed stop");
            test.assertTrue(owner.message.contains("offline") && owner.message.contains("stopped"), owner.message);
            test.assertValueEqual(attempts.size(), 7, "Billed offline group");
            owner.literals.clear();
            guest.literals.clear();
            owner.fixture.failProfileWrite(test, () -> command("TeamNova {rename NewNova}", 1));
        }).thenWaitUntil(() -> test.assertTrue(sessions.state(NOVA) == SessionManager.State.OFFLINE
                && owner.literals.stream().anyMatch(s -> s.contains("could not be saved")), "Profile failure retirement"))
                .thenExecuteAfter(3, () -> {
            test.assertTrue(owner.literals.size() == 2 && owner.literals.getFirst().contains("Saving profile")
                    && owner.literals.stream().noneMatch(s -> s.contains("NewNova"))
                    && owner.literals.getLast().contains("Profiles are disabled")
                    && !owner.literals.getLast().contains("profiles.json"), "Write receipts " + owner.literals);
            test.assertTrue(guest.literals.isEmpty(), "Disclosed a profile failure");
            command("NewNova {join}", 0);
        }).thenSucceed();
    }
}
