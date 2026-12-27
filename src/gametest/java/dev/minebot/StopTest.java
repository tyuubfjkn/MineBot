package dev.minebot;

import carpet.fakes.ServerPlayerInterface;
import carpet.helpers.EntityPlayerActionPack.Action;
import carpet.helpers.EntityPlayerActionPack.ActionType;
import carpet.patches.FakeClientConnection;
import com.mojang.authlib.GameProfile;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.carpet.ActionDriver;
import dev.minebot.task.Step;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

public final class StopTest {
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000066"));
    private static final List<Step> FOLLOW = List.of(new Step("follow", "owner", 0));

    @GameTest(environment = "minebot-gametest:stop", maxTicks = 500)
    public void stopInputsAndDelayedBreak(GameTestHelper test) throws ReflectiveOperationException {
        var level = test.getLevel();
        var server = level.getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        var camp = test.absolutePos(new BlockPos(2, 1, 2));
        for (int x = 1; x <= 3; x++) {
            for (int z = 1; z <= 3; z++) test.setBlock(x, 0, z, Blocks.STONE);
        }
        var profile = new GameProfile(UUID.randomUUID(), "Instructor");
        var owner = new ServerPlayer(server, level, profile, ClientInformation.createDefault());
        var fixture = new SessionFixture(test, owner);
        owner.snapTo(Vec3.atBottomCenterOf(camp.west()), 0, 0);
        server.getPlayerList().placeNewPlayer(new FakeClientConnection(PacketFlow.SERVERBOUND), owner,
                CommonListenerCookie.createInitial(profile, false));
        owner.setGameMode(GameType.SURVIVAL);
        owner.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        owner.setOnGround(true);
        var world = server.getWorldPath(LevelResource.ROOT);
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var config = Files.writeString(world.resolve("stop-test.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000066","name":"MB-Halt",
                         "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}]}
                        """.formatted(world.toAbsolutePath().normalize().getFileName(), ID.value(), profile.id(),
                                camp.getX(), camp.getY(), camp.getZ()));
                return SessionFixture.prepareSession(config, world);
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        });
        fixture.whenReady(test, loaded, manager -> {
            manager.join(profile.id(), ID);
            test.assertValueEqual(manager.state(ID), SessionManager.State.JOINING, "Joining");
            manager.stop(profile.id(), ID);
            test.startSequence().thenWaitUntil(() -> test.assertTrue(manager.body(ID).isPresent(), "Joining"))
                    .thenExecute(() -> exercise(test, owner, camp, manager));
        });
    }

    private static void exercise(GameTestHelper test, ServerPlayer owner, BlockPos camp, SessionManager manager) {
        var bot = manager.body(ID).orElseThrow();
        var id = owner.getUUID();
        var slot = manager.task(ID).orElseThrow();
        var pack = ((ServerPlayerInterface) bot).getActionPack();
        var level = bot.level();
        var inventory = bot.getInventory();
        test.assertTrue(slot.status().contains("stopped"), "Stop lost on join");
        var following = slot.begin(UUID.randomUUID());
        test.assertTrue(slot.accept(following, FOLLOW), "Accept follow");
        var pending = slot.begin(UUID.randomUUID());
        pack.look(90, -20).setForward(0.2F).setStrafing(0.1F).start(ActionType.JUMP, Action.continuous());
        test.assertValueEqual(bot.getYRot(), 90F, "Yaw");
        test.assertValueEqual(bot.getXRot(), -20F, "Pitch");
        var target = camp.south();
        var control = target.west();
        test.startSequence().thenWaitUntil(() -> {
            test.assertTrue(bot.getY() > camp.getY() && bot.getX() < camp.getX() + 0.5, "Moved and jumped");
        }).thenExecute(() -> {
            manager.stop(id, ID);
            manager.stop(id, ID);
            test.assertTrue(!slot.accept(pending, FOLLOW), "Late model restarted movement");
            slot.runIfCurrent(following, () -> pack.setForward(1));
        }).thenExecuteAfter(1, () -> {
            test.assertTrue(bot.zza == 0 && bot.xxa == 0 && !bot.isJumping(), "Inputs survived stop");
        }).thenWaitUntil(() -> test.assertTrue(bot.onGround(), "Landing"))
                .thenExecute(() -> {
                    inventory.setItem(1, new ItemStack(Items.SHIELD));
                    pack.setSlot(2);
                    test.assertValueEqual(inventory.getSelectedSlot(), 1, "Hotbar slot");
                    pack.look(0, -30).start(ActionType.USE, Action.continuous());
                }).thenWaitUntil(() -> test.assertTrue(bot.isBlocking(), "Shield"))
                .thenExecute(() -> manager.waitHere(id, ID))
                .thenExecuteAfter(1, () -> {
                    test.assertTrue(!bot.isUsingItem() && slot.status().contains("waiting"), "Wait held shield");
                    bot.getFoodData().setFoodLevel(10);
                    inventory.setItem(1, new ItemStack(Items.BREAD, 2));
                    pack.start(ActionType.USE, Action.continuous());
                }).thenWaitUntil(() -> test.assertTrue(bot.getTicksUsingItem() >= 5, "Eating"))
                .thenExecute(() -> manager.stop(id, ID))
                .thenExecuteAfter(36, () -> {
                    test.assertTrue(!bot.isUsingItem() && inventory.countItem(Items.BREAD) == 2, "Ate after stop");
                    inventory.setItem(1, new ItemStack(Items.BOW));
                    inventory.setItem(2, new ItemStack(Items.ARROW));
                    pack.start(ActionType.USE, Action.continuous());
                }).thenWaitUntil(() -> test.assertTrue(bot.getTicksUsingItem() >= 20, "Drawn bow"))
                .thenExecute(() -> manager.stop(id, ID))
                .thenExecuteAfter(1, () -> {
                    test.assertTrue(!bot.isUsingItem() && inventory.countItem(Items.ARROW) == 1, "Stop shot the bow");
                    inventory.setItem(1, new ItemStack(Items.COBBLESTONE, 2));
                    pack.lookAt(Vec3.atBottomCenterOf(target)).start(ActionType.USE, Action.once());
                    manager.stop(id, ID);
                }).thenExecuteAfter(1, () -> {
                    test.assertTrue(level.isEmptyBlock(target), "Queued placement ran after stop");
                    pack.start(ActionType.USE, Action.once());
                }).thenExecuteAfter(3, () -> {
                    test.assertTrue(level.isEmptyBlock(target), "Unpermitted Carpet use placed a block");
                    test.assertValueEqual(inventory.countItem(Items.COBBLESTONE), 2, "Unpermitted use spent stock");
                    owner.getInventory().setSelectedItem(new ItemStack(Items.COBBLESTONE, 2));
                    var hit = new BlockHitResult(Vec3.atBottomCenterOf(target), Direction.UP, target.below(), false);
                    owner.gameMode.useItemOn(owner, level, owner.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
                    test.assertTrue(level.getBlockState(target).is(Blocks.COBBLESTONE), "Human placement blocked");
                })
                .thenExecute(() -> {
                    manager.stop(id, ID);
                    test.assertValueEqual(owner.getInventory().countItem(Items.COBBLESTONE), 1, "Placement cost");
                    inventory.setItem(1, new ItemStack(Items.IRON_PICKAXE));
                    pack.lookAt(Vec3.atCenterOf(target)).start(ActionType.ATTACK, Action.continuous());
                }).thenExecuteAfter(2, () -> {
                    test.assertTrue(GameTestApi.isSwinging(bot), "Pick swing");
                    manager.stop(id, ID);
                }).thenExecuteAfter(15, () -> {
                    test.assertTrue(level.getBlockState(target).is(Blocks.COBBLESTONE), "Attack persisted");
                    test.setBlock(1, 1, 3, Blocks.COBBLESTONE);
                    owner.getInventory().setItem(0, new ItemStack(Items.IRON_PICKAXE));
                    earlyStop(owner, control);
                    earlyStop(bot, target);
                    ActionDriver.release(owner);
                    manager.stop(id, ID);
                }).thenExecuteAfter(20, () -> {
                    var late = slot.begin(UUID.randomUUID());
                    manager.onTransition(owner, "changed dimension");
                    test.assertTrue(!slot.accept(late, FOLLOW), "Stale result after owner change");
                    var next = manager.task(ID).orElseThrow();
                    var last = next.begin(UUID.randomUUID());
                    manager.leave(id, ID);
                    test.assertTrue(!next.accept(last, FOLLOW), "Stale result after logout");
                    test.assertTrue(level.isEmptyBlock(control), "Unmanaged delayed break was cancelled");
                    test.assertTrue(level.getBlockState(target).is(Blocks.COBBLESTONE), "Delayed break survived stop");
                }).thenSucceed();
    }

    private static void earlyStop(ServerPlayer player, BlockPos target) {
        for (var action : List.of(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
                ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK)) {
            player.gameMode.handleBlockBreakAction(target, action, Direction.NORTH, player.level().getMaxY(), 0);
        }
    }
}
