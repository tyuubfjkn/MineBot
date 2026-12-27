package dev.minebot;

import carpet.fakes.ClientConnectionInterface;
import com.mojang.authlib.GameProfile;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.AiCommand;
import dev.minebot.task.Step;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

public final class OverheadTest {
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000079"));

    /** Capture outbound packets below the vanilla listener without opening a socket. */
    static final class Viewer extends Connection {
        final ServerPlayer player;
        final SessionFixture fixture;
        final Set<Integer> labels = new HashSet<>();
        final List<String> literals = new ArrayList<>();
        final List<ClientboundPlayerInfoUpdatePacket.Entry> additions = new ArrayList<>();
        String text = "", message = "";
        Vec3 position;
        int spawns, updates, messages;

        Viewer(GameTestHelper test, BlockPos at, String name) throws ReflectiveOperationException {
            super(PacketFlow.SERVERBOUND);
            var channel = new EmbeddedChannel();
            ((ClientConnectionInterface) (Connection) this).setChannel(channel);
            var server = test.getLevel().getServer();
            var profile = new GameProfile(UUID.randomUUID(), name);
            player = new ServerPlayer(server, test.getLevel(), profile, ClientInformation.createDefault());
            fixture = new SessionFixture(test, player);
            player.snapTo(Vec3.atBottomCenterOf(at), 0, 0);
            server.getPlayerList().placeNewPlayer(this, player, CommonListenerCookie.createInitial(profile, false));
            player.setGameMode(GameType.SURVIVAL);
            player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            player.setOnGround(true);
        }

        @Override public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> info, T listener) {}

        @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
            if (packet instanceof ClientboundPlayerInfoUpdatePacket update) {
                additions.addAll(update.newEntries());
            } else if (packet instanceof ClientboundAddEntityPacket add
                    && "minecraft:text_display".equals(BuiltInRegistries.ENTITY_TYPE.getKey(add.getType()).toString())) {
                labels.add(add.getId());
                spawns++;
                position = new Vec3(add.getX(), add.getY(), add.getZ());
                text = "";
            } else if (packet instanceof ClientboundSetEntityDataPacket data && labels.contains(data.id())) {
                for (var value : data.packedItems()) if (value.value() instanceof Component line) {
                    text = line.getString();
                    updates++;
                }
            } else if (packet instanceof ClientboundEntityPositionSyncPacket move && labels.contains(move.id())) {
                position = GameTestApi.position(move);
            } else if (packet instanceof ClientboundRemoveEntitiesPacket remove) {
                labels.removeAll(GameTestApi.removedIds(remove));
            } else if (packet instanceof ClientboundSystemChatPacket chat) {
                messages++;
                message = chat.content().getString();
                if (chat.content().getContents() instanceof PlainTextContents) literals.add(message);
            }
        }
    }

    @GameTest(environment = "minebot-gametest:overhead", maxTicks = 400)
    public void oneDisplayPerSession(GameTestHelper test) throws ReflectiveOperationException {
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        for (int x = 0; x <= 4; x++)
            for (int z = 1; z <= 3; z++) test.setBlock(x, 0, z, Blocks.STONE);
        var camp = test.absolutePos(new BlockPos(2, 1, 2));
        var owner = new Viewer(test, camp.west(2), "Captain");
        var visitor = new Viewer(test, camp.east(2), "Guest");
        var world = server.getWorldPath(LevelResource.ROOT);
        var ownerId = owner.player.getUUID();
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var config = Files.writeString(world.resolve("overhead-test.json"), """
                        {"bots":[{"world":"%s","id":"%s","owner":"%s",
                         "body":"00000000-0000-8000-8000-000000000079","name":"MB-Guide",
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
            test.startSequence().thenWaitUntil(() -> tracked(test, manager, owner, visitor))
                    .thenExecuteAfter(3, () -> exercise(test, manager, owner, visitor));
        });
    }

    private static void tracked(GameTestHelper test, SessionManager manager, Viewer owner, Viewer visitor) {
        test.assertTrue(manager.body(ID).isPresent(), "Joining");
        var viewers = PlayerLookup.tracking(manager.body(ID).orElseThrow());
        test.assertTrue(viewers.containsAll(List.of(owner.player, visitor.player)), "Waiting for vanilla tracking");
    }

    private static void exercise(GameTestHelper test, SessionManager manager, Viewer owner, Viewer visitor) {
        var bot = manager.body(ID).orElseThrow();
        test.assertValueEqual(owner.labels.size(), 1, "Missing live display");
        test.assertValueEqual(visitor.labels, owner.labels, "Expected one shared display");
        int original = owner.labels.iterator().next();
        test.assertTrue(bot.level().getEntity(original) == null, "Saved an overhead to the world");
        var tool = new ItemStack(Items.IRON_PICKAXE);
        tool.setDamageValue(47);
        bot.getInventory().setSelectedItem(tool);
        bot.setHealth(15.5F);
        bot.getFoodData().setFoodLevel(14);
        bot.snapTo(bot.position().add(0, 0, 0.25), 0, 0);
        var slot = manager.task(ID).orElseThrow();
        test.assertTrue(slot.accept(slot.begin(UUID.randomUUID()), List.of(
                new Step("mine_iron", "private coordinates", 3))), "Task refused");
        test.startSequence().thenExecuteAfter(6, () -> {
            test.assertValueEqual(owner.spawns, 1, "Respawned on movement");
            test.assertValueEqual(owner.position.z, bot.getZ(), "Stale movement");
            test.assertTrue(owner.position.y > bot.getY() + bot.getBbHeight(), "Covered bot");
            test.assertValueEqual(visitor.text, "HP 15.5/20 · Food 14/20\nMining iron 0/3", "Public data");
            int received = visitor.messages;
            test.assertValueEqual(AiCommand.dispatch(owner.player, "MB-Guide {status}"), 1, "Owner status");
            test.assertValueEqual(visitor.messages, received, "Visitor messages during owner status");
            test.assertTrue(owner.message.contains("iron_pickaxe") && owner.message.contains("203/250")
                    && owner.message.contains("35") && owner.message.contains("0/3"), "Bad details " + owner.message);
            test.assertValueEqual(AiCommand.dispatch(visitor.player, "MB-Guide {status}"), 0, "Visitor status");
            test.assertTrue(!visitor.message.contains("pickaxe"), "Leaked owner status");
            manager.stop(owner.player.getUUID(), ID);
            test.setBlock(3, 2, 2, Blocks.STONE);
            checkStopped(test, manager, owner, visitor, original);
        });
    }

    private static void checkStopped(GameTestHelper test, SessionManager manager, Viewer owner, Viewer visitor,
                                     int original) {
        test.startSequence().thenExecuteAfter(1, () -> {
            test.assertTrue(owner.text.endsWith("Stopped"), "Stale action after stop");
            test.assertTrue(visitor.labels.isEmpty(), "Visible through wall");
            test.setBlock(3, 2, 2, Blocks.AIR);
        }).thenExecuteAfter(2, () -> {
            test.assertValueEqual(visitor.labels, Set.of(original), "Wrong display after wall removed");
            test.assertValueEqual(visitor.text, owner.text, "Missing full metadata on reappearance");
            test.assertValueEqual(owner.updates, 3, "Redundant metadata");
            manager.leave(ID);
            test.assertTrue(owner.labels.isEmpty() && visitor.labels.isEmpty(), "Stale display after leave");
            owner.fixture.joinActive(ID);
        }).thenWaitUntil(() -> tracked(test, manager, owner, visitor)).thenExecuteAfter(2, () -> {
            test.assertValueEqual(owner.labels.size(), 1, "Wrong count after rejoin");
            test.assertTrue(!owner.labels.contains(original), "Old display reused across sessions");
            var next = manager.body(ID).orElseThrow();
            GameTestApi.clearInvulnerability(next);
            // Carpet's die() restores health before scheduling the disconnect.
            test.assertTrue(next.hurtServer(next.level(), next.damageSources().genericKill(), Float.MAX_VALUE),
                    "Lethal damage rejected");
            test.assertTrue(owner.labels.isEmpty() && visitor.labels.isEmpty(), "Death cleanup");
        }).thenWaitUntil(() -> test.assertValueEqual(manager.state(ID), SessionManager.State.OFFLINE, "Death logout"))
                .thenExecute(() -> {
            test.assertValueEqual(owner.spawns, 2, "Recreated display on a dying body");
        }).thenSucceed();
    }
}
