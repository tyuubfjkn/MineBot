package dev.minebot;

import carpet.fakes.ClientConnectionInterface;
import com.mojang.authlib.GameProfile;
import dev.minebot.bot.BotId;
import dev.minebot.bot.SessionManager;
import dev.minebot.command.MineBotCommand;
import dev.minebot.task.Step;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Team;

public final class OverheadTest {
    private static final BotId ID = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000079"));

    /** Capture outbound packets below the vanilla listener without opening a socket. */
    static final class Viewer extends Connection {
        final ServerPlayer player;
        final SessionFixture fixture;
        final Set<Integer> labels = new HashSet<>();
        final List<String> literals = new ArrayList<>();
        final List<String> chat = new ArrayList<>();
        int masks;
        final List<ClientboundPlayerInfoUpdatePacket.Entry> additions = new ArrayList<>();
        final Map<UUID, String> tab = new HashMap<>();
        String text = "", message = "";
        Vec3 position;
        int spawns, updates, messages;
        int watched = -1, watchedPackets;

        Viewer(GameTestHelper test, BlockPos at, String name) throws ReflectiveOperationException {
            this(test, at, new GameProfile(UUID.randomUUID(), name));
        }

        Viewer(GameTestHelper test, BlockPos at, GameProfile profile) throws ReflectiveOperationException {
            this(test, at, new ServerPlayer(test.getLevel().getServer(), test.getLevel(), profile,
                    ClientInformation.createDefault()));
        }

        Viewer(GameTestHelper test, BlockPos at, ServerPlayer player) throws ReflectiveOperationException {
            super(PacketFlow.SERVERBOUND);
            var channel = new EmbeddedChannel();
            ((ClientConnectionInterface) (Connection) this).setChannel(channel);
            var server = test.getLevel().getServer();
            this.player = player;
            fixture = new SessionFixture(test, player);
            player.snapTo(Vec3.atBottomCenterOf(at), 0, 0);
            server.getPlayerList().placeNewPlayer(this, player, CommonListenerCookie.createInitial(player.getGameProfile(), false));
            player.setGameMode(GameType.SURVIVAL);
            player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            player.setOnGround(true);
        }

        @Override public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> info, T listener) {}

        @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
            // Count metadata even after removal, when the simulated client would discard it.
            if (packet instanceof ClientboundSetEntityDataPacket data && data.id() == watched) watchedPackets++;
            if (packet instanceof ClientboundPlayerInfoUpdatePacket update) {
                additions.addAll(update.newEntries());
                if (update.actions().contains(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME))
                    for (var entry : update.entries()) {
                        var value = entry.displayName();
                        tab.put(entry.profileId(), value == null ? null : value.getString());
                    }
            } else if (packet instanceof ClientboundSetPlayerTeamPacket team && team.getPlayers().contains("MB-Guide")
                    && team.getParameters().isPresent()) {
                masks++;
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
                this.chat.add(message);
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
            String mining = "MB-Guide\nHP 15.5/20 · Food 14/20\nMining iron 0/3";
            test.assertValueEqual(owner.text, mining, "Owner name, vitals and task");
            test.assertValueEqual(visitor.text, mining, "Visitor name, vitals and task");
            int received = visitor.messages;
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, "bot status MB-Guide"), 1, "Owner status");
            test.assertValueEqual(visitor.messages, received, "Visitor messages during owner status");
            test.assertTrue(owner.message.contains("iron_pickaxe") && owner.message.contains("203/250")
                    && owner.message.contains("35") && owner.message.contains("0/3"), "Bad details " + owner.message);
            test.assertValueEqual(MineBotCommand.dispatch(visitor.player, "bot status MB-Guide"), 0, "Visitor status");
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
            visibility(test, manager, owner, visitor, original);
            rename(test, manager, owner, visitor, original);
            rejoin(test, manager, owner, visitor, original);
        });
    }

    private static void rename(GameTestHelper test, SessionManager manager, Viewer owner, Viewer visitor, int id) {
        var body = manager.body(ID).orElseThrow();
        var profile = body.getGameProfile();
        var inventory = body.getInventory();
        var actual = body.getUUID();
        var human = owner.player.getUUID();
        test.assertValueEqual(visitor.tab.get(actual), "MB-Guide", "Missing initial Tab name");
        for (String alias : List.of("Pilot", "Captain", "MB-Guide")) {
            String selector = owner.tab.get(actual);
            test.assertValueEqual(MineBotCommand.dispatch(owner.player, alias.equals("MB-Guide")
                    ? "bot resetname " + selector : "bot rename " + selector + " " + alias), 1, owner.message);
            owner.fixture.awaitProfiles();
            manager.updateDisplays();
            test.assertTrue(manager.body(ID).orElseThrow() == body && body.getGameProfile() == profile
                    && body.getInventory() == inventory && body.getScoreboardName().equals("MB-Guide"), "Replaced body");
            test.assertValueEqual(body.getDisplayName().getString(), alias, "Vanilla system name");
            for (var viewer : List.of(owner, visitor)) {
                test.assertValueEqual(viewer.tab.get(actual), alias, "Wrong Tab entry");
                test.assertTrue(viewer.tab.get(human) == null, "Modified the human's Tab entry");
                expect(test, viewer, id, true, alias + "\nHP 15.5/20 · Food 14/20\nStopped", "Renamed");
            }
        }
    }

    private static void visibility(GameTestHelper test, SessionManager manager, Viewer owner, Viewer visitor, int id) {
        var bot = manager.body(ID).orElseThrow();
        var chunks = bot.level().getChunkSource();
        var view = visitor.player.getChunkTrackingView();
        int spawns = visitor.spawns;
        visitor.watched = id;
        // Exercise the actual tracker and Fabric STOP_TRACKING without travelling to new chunks.
        try {
            visitor.player.setChunkTrackingView(ChunkTrackingView.EMPTY);
            chunks.move(visitor.player);
            test.assertFalse(PlayerLookup.tracking(bot).contains(visitor.player), "Still tracking the body");
            test.assertTrue(visitor.labels.isEmpty(), "No immediate cleanup on tracking loss");
            bot.setHealth(5);
            manager.updateDisplays();
            test.assertValueEqual(owner.text, "MB-Guide\nHP 5/20 · Food 14/20\nLow HP", "Owner health change");
            test.assertValueEqual(visitor.spawns, spawns, "Untracked respawn");
            test.assertValueEqual(visitor.watchedPackets, 0, "Untracked update");
        } finally {
            visitor.player.setChunkTrackingView(view);
            chunks.move(visitor.player);
        }
        tracked(test, manager, owner, visitor);
        manager.updateDisplays();
        test.assertValueEqual(visitor.spawns, spawns + 1, "Late tracking spawn");
        test.assertValueEqual(visitor.labels, Set.of(id), "Late tracking identity");
        test.assertValueEqual(visitor.text, owner.text, "Late viewer missed current health");
        test.assertValueEqual(owner.spawns, 1, "Retracking disturbed owner");
        bot.setHealth(15.5F);
        manager.updateDisplays();

        var board = test.getLevel().getServer().getScoreboard();
        test.assertTrue(bot.getTeam() == null && owner.player.getTeam() == null && visitor.player.getTeam() == null,
                "Unexpected server team");
        test.assertTrue(board.getPlayerTeam("mbqa_allies") == null && board.getPlayerTeam("mbqa_others") == null,
                "Fixture team names in use");
        var allies = board.addPlayerTeam("mbqa_allies");
        var others = board.addPlayerTeam("mbqa_others");
        String account = bot.getScoreboardName();
        String stopped = "MB-Guide\nHP 15.5/20 · Food 14/20\nStopped";
        try {
            board.addPlayerToTeam(owner.player.getScoreboardName(), allies);
            board.addPlayerToTeam(visitor.player.getScoreboardName(), others);
            int ownerMasks = owner.masks;
            int visitorMasks = visitor.masks;
            // Both score updates arrive between two display ticks. Each client loses its temporary membership.
            board.addPlayerToTeam(account, allies);
            board.removePlayerFromTeam(account, allies);
            manager.updateDisplays();
            manager.updateDisplays();
            int expected = WorldTestTypes.NATIVE_NAME_DISTANCE ? 0 : 1;
            test.assertValueEqual(owner.masks, ownerMasks + expected, "Same-tick team change lost owner mask");
            test.assertValueEqual(visitor.masks, visitorMasks + expected, "Same-tick team change lost guest mask");
            test.assertTrue(bot.getTeam() == null && owner.player.getTeam() == allies && visitor.player.getTeam() == others,
                    "Changed real memberships on quick removal");
            board.addPlayerToTeam(account, allies);
            allies.setAllowFriendlyFire(false);
            allies.setCollisionRule(Team.CollisionRule.NEVER);
            allies.setSeeFriendlyInvisibles(true);
            for (var rule : List.of(Team.Visibility.HIDE_FOR_OTHER_TEAMS, Team.Visibility.HIDE_FOR_OWN_TEAM,
                    Team.Visibility.NEVER, Team.Visibility.ALWAYS)) {
                allies.setNameTagVisibility(rule);
                manager.updateDisplays();
                boolean supported = WorldTestTypes.NATIVE_NAME_DISTANCE;
                expect(test, owner, id, supported && (rule == Team.Visibility.ALWAYS
                        || rule == Team.Visibility.HIDE_FOR_OTHER_TEAMS), stopped, "Owner " + rule);
                expect(test, visitor, id, supported && (rule == Team.Visibility.ALWAYS
                        || rule == Team.Visibility.HIDE_FOR_OWN_TEAM), stopped, "Visitor " + rule);
                test.assertTrue(bot.getTeam() == allies && owner.player.getTeam() == allies
                        && visitor.player.getTeam() == others && bot.getScoreboardName().equals(account)
                        && allies.getNameTagVisibility() == rule && !allies.isAllowFriendlyFire()
                        && allies.getCollisionRule() == Team.CollisionRule.NEVER, "Mutated real team " + rule);
            }
            bot.setInvisible(true);
            manager.updateDisplays();
            test.assertTrue(owner.labels.isEmpty() && visitor.labels.isEmpty(), "Invisible ally exposed");
            bot.setInvisible(false);
            board.removePlayerFromTeam(account, allies);
            manager.updateDisplays();
            expect(test, owner, id, true, stopped, "Recovered owner");
            expect(test, visitor, id, true, stopped, "Recovered visitor");
            bot.setInvisible(true);
            manager.updateDisplays();
            test.assertTrue(owner.labels.isEmpty() && visitor.labels.isEmpty(), "Invisible body exposed");
        } finally {
            bot.setInvisible(false);
            board.removePlayerTeam(allies);
            board.removePlayerTeam(others);
        }
        manager.updateDisplays();
        expect(test, owner, id, true, stopped, "Visible owner");
        expect(test, visitor, id, true, stopped, "Visible visitor");
    }

    private static void expect(GameTestHelper test, Viewer viewer, int id, boolean visible, String text, String phase) {
        test.assertValueEqual(viewer.labels, visible ? Set.of(id) : Set.<Integer>of(), phase);
        if (visible) test.assertValueEqual(viewer.text, text, phase + " metadata");
    }

    private static void rejoin(GameTestHelper test, SessionManager manager, Viewer owner, Viewer visitor, int original) {
        int before = owner.spawns;
        manager.leave(ID);
        test.assertTrue(owner.labels.isEmpty() && visitor.labels.isEmpty(), "Stale display after leave");
        owner.fixture.joinActive(ID);
        test.startSequence().thenWaitUntil(() -> tracked(test, manager, owner, visitor)).thenExecuteAfter(2, () -> {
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
            test.assertValueEqual(owner.spawns, before + 1, "Recreated display on a dying body");
        }).thenSucceed();
    }
}
