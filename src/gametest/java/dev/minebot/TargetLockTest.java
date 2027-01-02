package dev.minebot;

import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.task.Step;
import dev.minebot.world.WorldWatch;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

public final class TargetLockTest {
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000109"));

    @GameTest(environment = "minebot-gametest:targets", maxTicks = 400)
    public void replacedOreIsNotOriginal(GameTestHelper test) throws ReflectiveOperationException {
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        for (int x = 0; x <= 4; x++)
            for (int z = 0; z <= 4; z++) test.setBlock(x, 0, z, Blocks.STONE);
        var feet = test.absolutePos(new BlockPos(2, 1, 1)).immutable();
        var camp = feet.east(2);
        var owner = new OverheadTest.Viewer(test, feet, "Prospector");
        var ownerId = owner.player.getUUID();
        var world = server.getWorldPath(LevelResource.ROOT);
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var dir = Files.createDirectory(world.resolve("target-test"));
                var name = world.toAbsolutePath().normalize().getFileName();
                var config = Files.writeString(dir.resolve("bots.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000109","name":"MB-Ore",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(name, ID.value(), ownerId, camp.getX(), camp.getY(), camp.getZ()));
                Files.writeString(dir.resolve("policy.json"), """
                        {"allowedWorlds":["%s"],"allowedRegions":[%s],"deniedRegions":[%s]}
                        """.formatted(name, region(name.toString(), feet.west(2), feet.offset(2, 2, 3)),
                                region(name.toString(), feet.offset(2, 1, 2), feet.offset(2, 1, 2))));
                return SessionFixture.prepareSession(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        owner.fixture.whenActive(test, loaded, manager -> {
            owner.fixture.joinActive(ID);
            test.startSequence().thenWaitUntil(() -> test.assertTrue(manager.body(ID).isPresent(), "Joining"))
                    .thenExecute(() -> exercise(test, manager, owner.player, feet));
        });
    }

    private static String region(String world, BlockPos low, BlockPos high) {
        return """
                {"world":"%s","dimension":"minecraft:overworld","min":[%d,%d,%d],"max":[%d,%d,%d]}
                """.formatted(world, low.getX(), low.getY(), low.getZ(), high.getX(), high.getY(), high.getZ());
    }

    private static void obliqueView(GameTestHelper test, SessionManager sessions, ServerPlayer owner, BlockPos feet) {
        var level = test.getLevel();
        var slot = sessions.task(ID).orElseThrow();
        var root = feet.above().south(2);
        var east = root.east();
        var covered = root.south();
        for (var pos : List.of(root.west(), root, east, covered))
            level.setBlockAndUpdate(pos, Blocks.IRON_ORE.defaultBlockState());
        // Offset just west of the exact edge tie so the root clips the centre ray at any world origin.
        owner.snapTo(Vec3.atBottomCenterOf(feet.west(2).north()).add(-0.125, 0, 0), -35.31F, 0);
        var lock = sessions.watch().lockIron(owner, slot.begin(UUID.randomUUID()), 8).orElseThrow();
        test.assertValueEqual(lock.positions().getFirst(), root, "Changed the pointed root");
        test.assertTrue(lock.valid(root.west()) && lock.valid(east), "Missed an exposed ore face");
        test.assertTrue(!lock.valid(covered), "Saw through the front row");
        for (var blocker : List.of(Blocks.STONE, Blocks.WATER)) {
            level.setBlockAndUpdate(east.north(), blocker.defaultBlockState());
            var screened = sessions.watch().lockIron(owner, slot.begin(UUID.randomUUID()), 8).orElseThrow();
            test.assertTrue(screened.valid(root) && !screened.valid(east), "Saw through " + blocker);
        }
        level.setBlockAndUpdate(east.north(), Blocks.AIR.defaultBlockState());
        var body = sessions.body(ID).orElseThrow();
        var camp = body.position();
        body.snapTo(Vec3.atBottomCenterOf(east.north().below()).add(-0.15, 0, 0.1), 0, 0);
        var blocked = sessions.watch().lockIron(owner, slot.begin(UUID.randomUUID()), 8).orElseThrow();
        test.assertTrue(blocked.valid(root) && !blocked.valid(east), "Saw through another player");
        body.snapTo(camp, 0, 0);
        slot.stop();
        level.removeBlock(root.west(), false);
    }

    private static void exercise(GameTestHelper test, SessionManager sessions, ServerPlayer owner, BlockPos feet) {
        obliqueView(test, sessions, owner, feet);
        var level = test.getLevel();
        var slot = sessions.task(ID).orElseThrow();
        var watch = sessions.watch();
        var zone = sessions.workZone();
        var pointed = feet.above().south(2);
        var neighbour = pointed.east();
        var denied = pointed.east(2);
        var hidden = pointed.south();
        var diagonal = pointed.west().below();
        for (var pos : List.of(pointed, denied, hidden, diagonal))
            level.setBlockAndUpdate(pos, Blocks.IRON_ORE.defaultBlockState());
        level.setBlockAndUpdate(neighbour, Blocks.DEEPSLATE_IRON_ORE.defaultBlockState());
        level.setBlockAndUpdate(feet.west(), Blocks.CHEST.defaultBlockState());
        owner.snapTo(Vec3.atBottomCenterOf(feet), 0, 0);
        test.assertTrue(zone.permits(ID, feet.west(2)) && !zone.permits(ID, feet.north()), "Area boundary");
        test.assertTrue(!zone.permits(ID, denied) && !zone.permits(ID, feet.west()), "Deny or chest ignored");
        test.assertTrue(!zone.permits(new BotId(UUID.randomUUID()), pointed), "Unknown body");
        for (var mode : GameType.values()) {
            owner.setGameMode(mode);
            test.assertTrue(zone.permits(ID, pointed), "Owner mode blocked delegated work " + mode);
            test.assertTrue(!zone.permits(ID, denied), "Owner mode bypassed work area " + mode);
        }
        owner.setGameMode(GameType.SURVIVAL);

        var ticket = slot.begin(UUID.randomUUID());
        test.assertTrue(watch.lockIron(sessions.body(ID).orElseThrow(), ticket, 8).isEmpty(), "Wrong issuer");
        test.assertTrue(new WorldWatch(sessions).lockIron(owner, ticket, 1).isEmpty(),
                "An unregistered observer issued an untracked lock");
        var lock = watch.lockIron(owner, ticket, 8).orElseThrow();
        owner.setYRot(180);
        test.assertValueEqual(lock.positions(), List.of(pointed, neighbour), "Wrong vein");
        test.assertTrue(lock.valid(pointed) && !lock.valid(ticket, pointed), "Pending request could act");
        test.assertTrue(slot.accept(ticket, List.of(new Step("mine_iron", "pointed", 8))), "Plan rejected");
        test.assertTrue(lock.valid(ticket, pointed), "Turning lost original ore");
        level.setBlockAndUpdate(pointed, Blocks.IRON_ORE.defaultBlockState());
        test.assertTrue(lock.valid(pointed), "No-op invalidated ore");
        level.removeBlock(pointed, false);
        test.assertTrue(!lock.valid(hidden), "Newly exposed ore joined");
        level.setBlockAndUpdate(pointed, Blocks.IRON_ORE.defaultBlockState());
        test.assertTrue(!lock.valid(pointed) && !lock.valid(diagonal) && !lock.valid(hidden), "Reused target");
        test.assertTrue(lock.valid(neighbour), "An unrelated write erased the entire vein");
        slot.stop();
        test.assertTrue(!lock.valid(neighbour), "Stop retained authorization");

        owner.setYRot(-49); // Hit the denied face away from its shared edge with the permitted neighbour.
        test.assertTrue(watch.lockIron(owner, slot.begin(UUID.randomUUID()), 8).isEmpty(), "Skipped denied root");
        owner.setYRot(0);
        var follow = slot.begin(ticket.requestId());
        test.assertTrue(slot.accept(follow, List.of(new Step("follow", "owner", 0))), "Follow refused");
        var next = slot.begin(ticket.requestId());
        var limited = watch.lockIron(owner, next, 1).orElseThrow();
        test.assertValueEqual(limited.positions(), List.of(pointed), "Exceeded requested cap");
        test.assertTrue(!limited.valid(follow, pointed), "Follow ticket inherited pending mining authority");
        test.assertTrue(watch.lockIron(owner, next, 8).isEmpty(), "Resampled same request");
        var current = watch.lockIron(owner, slot.begin(ticket.requestId()), 2).orElseThrow();
        test.assertTrue(!limited.valid(pointed) && current.valid(pointed), "Pending request transferred");
        // Exercise the registered callbacks deterministically while the test area is still force-loaded.
        ServerChunkEvents.CHUNK_UNLOAD.invoker().onChunkUnload(level, level.getChunkAt(pointed));
        test.assertTrue(!current.valid(pointed), "Chunk unload retained original generation");
        var pending = slot.begin(UUID.randomUUID());
        var last = watch.lockIron(owner, pending, 1).orElseThrow();
        test.assertTrue(slot.accept(pending, List.of(new Step("mine_iron", "pointed", 1))), "Plan rejected");
        test.assertTrue(sessions.pauseForSupplies(pending, 0, () -> last.valid(pointed), () -> 0), "Cannot pause");
        test.assertTrue(!last.valid(pending, pointed), "Paused ticket could act");
        sessions.body(ID).orElseThrow().getInventory().setSelectedItem(new ItemStack(Items.STONE_PICKAXE));
        sessions.resume(owner.getUUID(), ID);
        test.assertTrue(!last.valid(pending, pointed) && last.valid(slot.active().orElseThrow(), pointed),
                "Resume lost original or restored stale ticket");
        GameTestApi.fireUnload(level);
        test.assertTrue(!last.valid(pointed), "Level unload retained targets");
        test.succeed();
    }
}
