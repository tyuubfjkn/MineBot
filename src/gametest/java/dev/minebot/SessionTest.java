package dev.minebot;

import carpet.commands.PlayerCommand;
import carpet.patches.EntityPlayerMPFake;
import carpet.patches.FakeClientConnection;
import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.minebot.bot.BotId;
import dev.minebot.bot.ProfileStore;
import dev.minebot.bot.SessionManager;
import dev.minebot.carpet.ActionDriver;
import dev.minebot.task.Step;
import java.io.IOException;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;

public final class SessionTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID GUEST = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final BotId FIRST = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000011"));
    private static final BotId LATE = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000012"));
    private static final UUID FIRST_BODY = UUID.fromString("00000000-0000-8000-8000-000000000011");
    private static final UUID LATE_BODY = UUID.fromString("00000000-0000-8000-8000-000000000012");
    private static final BotId REVOKED = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000015"));
    private static final UUID REVOKED_BODY = UUID.fromString("00000000-0000-8000-8000-000000000015");

    @GameTest(maxTicks = 1000)
    public void profileHandoff(GameTestHelper test) {
        var root = test.getLevel().getServer().getWorldPath(LevelResource.ROOT);
        var check = CompletableFuture.runAsync(() -> {
            try {
                var world = Files.createTempDirectory(root, "profile-handoff-");
                var config = Files.writeString(world.resolve("bots.json"), "{\"bots\":[]}");
                var attempts = new AtomicInteger();
                // Keep the previous store open until the next real prepare observes the overlap.
                try (var previous = ProfileStore.open(world);
                     var next = SessionFixture.afterClose(() -> {
                         attempts.incrementAndGet();
                         try {
                             return SessionManager.prepare(config, world);
                         } catch (IOException overlap) {
                             if (!(overlap.getCause() instanceof OverlappingFileLockException)) throw overlap;
                             previous.close();
                             throw overlap;
                         }
                     })) {
                    if (attempts.get() != 2) throw new AssertionError("Expected one overlap, then a fresh open");
                }
                // A different process holding the file produces the same message without a JVM cause.
                for (var failure : new IOException[]{new IOException("World profiles already open"),
                        new IOException("Invalid binding data")}) {
                    attempts.set(0);
                    try {
                        SessionFixture.afterClose(() -> {
                            attempts.incrementAndGet();
                            throw failure;
                        });
                        throw new AssertionError("Swallowed unrelated failure");
                    } catch (IOException rejected) {
                        if (failure != rejected || attempts.get() != 1)
                            throw new AssertionError("Retried or replaced unrelated failure", rejected);
                    }
                }
            } catch (IOException error) {
                throw new AssertionError(error);
            }
        }, Thread::startVirtualThread);
        test.startSequence().thenWaitUntil(() -> test.assertTrue(check.isDone(), "Profile handoff"))
                .thenExecute(() -> {
                    if (check.isCompletedExceptionally()) test.fail(Component.literal(check.exceptionNow().toString()));
                }).thenSucceed();
    }

    @GameTest
    public void unrelatedCachedVersionEight(GameTestHelper test) throws ReflectiveOperationException {
        var server = test.getLevel().getServer();
        var id = UUID.fromString("00000000-0000-8000-8000-000000000123");
        var unrelated = connect(server, id, "OtherSynthetic", test.absolutePos(new BlockPos(1, 1, 1)));
        disconnect(unrelated);
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        PlayerCommand.register(dispatcher, GameTestCommands.validationContext(test));
        // Stop at Carpet's real preflight. Executing spawn would start a network profile lookup.
        var preflight = PlayerCommand.class.getDeclaredMethod("cantSpawn", CommandContext.class);
        preflight.setAccessible(true);
        for (String selector : new String[]{id.toString(), "OtherSynthetic"}) {
            String command = "player " + selector + " spawn";
            var parsed = dispatcher.parse(command, server.createCommandSourceStack());
            test.assertTrue(!(boolean) preflight.invoke(null, parsed.getContext().build(command)),
                    "Unrelated cached actor blocked by MineBot " + selector);
        }
        test.succeed();
    }

    @GameTest
    public void keepUnrelatedCarpetControls(GameTestHelper test) {
        var server = test.getLevel().getServer();
        var profile = new GameProfile(UUID.randomUUID(), "MB-Other");
        var unrelated = EntityPlayerMPFake.respawnFake(server, test.getLevel(), profile, ClientInformation.createDefault());
        var pos = test.absolutePos(new BlockPos(1, 1, 1));
        unrelated.snapTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0, 0);
        server.getPlayerList().placeNewPlayer(new FakeClientConnection(PacketFlow.SERVERBOUND), unrelated,
                CommonListenerCookie.createInitial(profile, false));
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        PlayerCommand.register(dispatcher, GameTestCommands.validationContext(test));
        try {
            test.assertValueEqual(dispatcher.execute("player MB-Other stop", server.createCommandSourceStack()),
                    1, "Unrelated Carpet fake must remain controllable");
        } catch (CommandSyntaxException ex) {
            throw new AssertionError(ex);
        } finally {
            disconnect(unrelated);
        }
        test.succeed();
    }

    @GameTest(environment = "minebot-gametest:session", maxTicks = 400)
    public void singleJoinOrCancel(GameTestHelper test) throws ReflectiveOperationException {
        var server = test.getLevel().getServer();
        // The in-process test server does not read dedicated server.properties.
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        BlockPos camp = test.absolutePos(new BlockPos(2, 1, 2));
        test.setBlock(2, 0, 2, Blocks.STONE);
        test.setBlock(1, 0, 2, Blocks.STONE);
        test.setBlock(3, 0, 2, Blocks.STONE);
        var owner = connect(server, OWNER, "TestOwner", camp.west());
        var fixture = new SessionFixture(test, owner);
        var guest = connect(server, GUEST, "Visitor", camp.east());
        fixture.defer(() -> {
            if (server.getPlayerList().getPlayer(GUEST) == guest) disconnect(guest);
        });
        var world = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        var playerData = server.getWorldPath(LevelResource.PLAYER_DATA_DIR).toAbsolutePath().normalize();
        var loaded = CompletableFuture.supplyAsync(() -> prepare(world, playerData, camp));
        var checks = new ArrayDeque<Runnable>();
        fixture.whenReady(test, loaded, checks::add, manager -> {
            // A failed assertion can strand an admission that stop() needs to drain before unlocking.
            fixture.defer(() -> checks.forEach(Thread::startVirtualThread));
            manager.registry().setLimit(OWNER, 3).toCompletableFuture().join();
            denied(test, () -> loaded.resultNow().bind(server, checks::add));
            denied(test, () -> manager.join(GUEST, FIRST));
            denied(test, () -> manager.registry().save(OWNER, FIRST, "VISITOR", null));
            denied(test, () -> manager.registry().resolve(OWNER, "MB-Existing"));
            denied(test, () -> manager.registry().resolve(OWNER, "MB-RealId"));
            denied(test, () -> manager.registry().resolve(OWNER, "RealName"));
            manager.registry().save(OWNER, REVOKED, "NewPlayer", null);
            manager.join(OWNER, REVOKED);
            fixture.runAdmission(checks.remove());
            test.startSequence().thenWaitUntil(() ->
                    test.assertValueEqual(manager.state(REVOKED), SessionManager.State.ONLINE, "Before revocation"))
                    .thenExecute(() -> {
                        revokeWhileOwnerPresent(test, manager, owner, camp);
                        manager.join(OWNER, FIRST);
                        // The visitor's centre remains in the next block, but their hitbox overlaps the camp.
                        guest.snapTo(camp.getX() + 1.05, camp.getY(), camp.getZ() + 0.5, 0, 0);
                        fixture.runAdmission(checks.remove());
                    }).thenWaitUntil(() -> test.assertTrue(manager.state(FIRST) != SessionManager.State.JOINING,
                            "Waiting for occupied camp check"))
                    .thenExecute(() -> {
                        test.assertValueEqual(count(server, FIRST_BODY), 0L, "Bodies overlapping a visitor");
                        test.assertValueEqual(manager.state(FIRST), SessionManager.State.OFFLINE, "Camp occupied");
                        test.assertTrue(server.services().nameToIdCache().get(FIRST_BODY).isEmpty(),
                                "A blocked camp briefly admitted a body");
                        guest.snapTo(camp.getX() + 1.5, camp.getY(), camp.getZ() + 0.5, 0, 0);
                        manager.join(OWNER, FIRST);
                        manager.join(OWNER, FIRST);
                        test.assertValueEqual(manager.state(FIRST), SessionManager.State.JOINING, "Joining");
                        fixture.runAdmission(checks.remove());
                    }).thenWaitUntil(() ->
                            test.assertValueEqual(manager.state(FIRST), SessionManager.State.ONLINE, "Joined"))
                    .thenExecute(() -> {
                        var body = manager.body(FIRST).orElseThrow();
                        test.assertTrue(body instanceof EntityPlayerMPFake && body.getUUID().equals(FIRST_BODY)
                                && body.blockPosition().equals(camp) && body.gameMode() == GameType.SURVIVAL
                                && !server.getPlayerList().isOp(body.nameAndId()), "Unsafe Carpet body");
                        test.assertValueEqual(count(server, FIRST_BODY), 1L, "Active bodies");
                        denied(test, () -> manager.leave(GUEST, FIRST));
                        assertCarpetDenied(test, guest);
                        manager.join(OWNER, LATE);
                        disconnect(owner);
                        manager.onLeave(owner);
                        denied(test, () -> manager.registry().save(OWNER, FIRST, "testowner", null));
                        manager.tick();
                        test.assertValueEqual(manager.state(LATE), SessionManager.State.LEAVING, "Cancelling");
                        fixture.runAdmission(checks.remove());
                    }).thenWaitUntil(() -> {
                        manager.tick();
                        test.assertValueEqual(manager.state(LATE), SessionManager.State.OFFLINE, "Cancelled");
                        test.assertValueEqual(manager.state(FIRST), SessionManager.State.OFFLINE, "Left");
                    }).thenExecute(() -> {
                        test.assertValueEqual(count(server, FIRST_BODY), 0L, "Orphans");
                        test.assertValueEqual(count(server, LATE_BODY), 0L, "Late bodies");
                        test.assertTrue(server.services().nameToIdCache().get(LATE_BODY).isEmpty(),
                                "A cancelled join briefly placed a player");
                        test.assertTrue(server.getPlayerList().getPlayer(GUEST) == guest, "Wrong removal");
                        assertOfflineDenied(test, server);
                    }).thenSucceed();
        });
    }

    /** Close the actual embedded transport just after a successful connection check, before LEAVE. */
    private static final class DroppingOwner extends ServerPlayer {
        final OverheadTest.Viewer viewer;
        int remaining;

        DroppingOwner(GameTestHelper test, String name, BlockPos feet) throws ReflectiveOperationException {
            super(test.getLevel().getServer(), test.getLevel(), new GameProfile(UUID.randomUUID(), name),
                    ClientInformation.createDefault());
            viewer = new OverheadTest.Viewer(test, feet, this);
        }

        @Override public boolean hasDisconnected() {
            boolean previous = super.hasDisconnected();
            if (!previous && remaining > 0 && --remaining == 0) {
                viewer.disconnect(Component.literal("Transport closed"));
                disconnect();
            }
            return previous;
        }
    }

    @GameTest(environment = "minebot-gametest:disconnect", maxTicks = 400)
    public void disconnectDuringActorChecks(GameTestHelper test) throws ReflectiveOperationException {
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        for (int x = 0; x <= 4; x++)
            for (int z = 0; z <= 4; z++) test.setBlock(x, 0, z, Blocks.STONE);
        var camp = test.absolutePos(new BlockPos(2, 1, 0)).immutable();
        var owners = new DroppingOwner[5];
        var ids = new BotId[owners.length];
        var rows = new String[owners.length];
        var world = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        for (int i = 0; i < owners.length; i++) {
            var feet = camp.south(i);
            owners[i] = new DroppingOwner(test, "DropOwner" + i, feet.west(2));
            ids[i] = new BotId(UUID.fromString("c011ec70-0000-4000-8000-00000000000" + i));
            rows[i] = row(owners[i].getUUID(), world, ids[i],
                    UUID.fromString("c011ec70-0000-8000-8000-00000000000" + i), "MB-Drop" + i, feet);
        }
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var config = Files.writeString(world.resolve("disconnect-test.json"),
                        "{\"bots\":[" + String.join(",", rows) + "]}");
                return SessionFixture.prepareSession(config, world);
            } catch (IOException failure) {
                throw new AssertionError(failure);
            }
        });
        owners[0].viewer.fixture.whenReady(test, loaded, manager -> {
            var sequence = test.startSequence();
            for (int i = 0; i < owners.length; i++) {
                int index = i;
                sequence.thenExecute(() -> manager.join(owners[index].getUUID(), ids[index]))
                        .thenWaitUntil(() -> test.assertTrue(manager.body(ids[index]).isPresent(), "Joining"));
            }
            sequence.thenExecuteAfter(3, () -> {
                for (int i = 0; i < owners.length; i++) {
                    var owner = owners[i];
                    var id = ids[i];
                    var bot = manager.body(id).orElseThrow();
                    var slot = manager.task(id).orElseThrow();
                    manager.runner().issue(owner.getUUID(), id, new Step("follow", "owner", 0));
                    var ticket = slot.active().orElseThrow();
                    var next = bot.blockPosition().east();
                    test.assertTrue(manager.reservations().claim(ticket, next), "No fixture reservation");
                    test.assertTrue(manager.guard().allow(ticket, next, "move"), "No fixture input");
                    ActionDriver.walk(bot, new Vec3(1, 0, 0), 0.4f, false);
                    bot.zza = 0.4f;
                    // First tick checks the roster, binding, then body. Also drop directly after
                    // a binding check, during Carpet input validation, and during a reservation lookup.
                    owner.remaining = i == 0 ? 3 : 1;
                    if (i == 1) {
                        manager.guard().beforeInput(id, bot);
                        test.assertTrue(bot.zza == 0, "Carpet could consume a stale input");
                    } else if (i == 2) {
                        test.assertFalse(manager.reservations().owns(ticket, next), "Stale reservation access");
                    } else if (i == 4) {
                        // The guard sampled a live body for a held move. Its permit renewal must fail closed.
                        owner.remaining = 6;
                        manager.guard().tick(id);
                        manager.guard().beforeInput(id, bot);
                        test.assertTrue(bot.zza == 0, "Discarded permit left Carpet input armed");
                    }
                    manager.tick();
                    manager.endTick();
                    test.assertFalse(owner.viewer.isConnected(), "Fixture connection stayed open");
                    test.assertTrue(manager.state(id) == SessionManager.State.OFFLINE && !slot.isCurrent(ticket)
                            && bot.zza == 0 && manager.reservations().size() == 0 && count(server, bot.getUUID()) == 0,
                            "Disconnected actor retained work or a body");
                }
                var closed = manager.stopAsync().toCompletableFuture();
                owners[0].viewer.fixture.await("Disconnect settlement", closed);
                test.startSequence().thenWaitUntil(() -> test.assertTrue(closed.isDone(), "Stopping"))
                        .thenExecute(() -> test.assertFalse(closed.isCompletedExceptionally(), "Missing logout evidence"))
                        .thenSucceed();
            });
        });
    }

    @GameTest(environment = "minebot-gametest:profile_failure", maxTicks = 400)
    public void profileFailureBetweenActorChecks(GameTestHelper test) throws ReflectiveOperationException {
        var server = test.getLevel().getServer();
        server.setUsesAuthentication(true);
        server.setUsingWhitelist(true);
        server.setEnforceWhitelist(true);
        var camp = test.absolutePos(new BlockPos(2, 1, 2)).immutable();
        for (int x = 1; x <= 4; x++)
            for (int z = 1; z <= 3; z++) test.setBlock(x, 0, z, Blocks.STONE);
        var a = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000018"));
        var b = new BotId(UUID.fromString("00000000-0000-4000-8000-000000000019"));
        var observer = new OverheadTest.Viewer(test, camp.west(), "FailureOwner");
        var failureOwner = observer.player.getUUID();
        var fixture = observer.fixture;
        var world = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
        var loaded = CompletableFuture.supplyAsync(() -> {
            try {
                var config = Files.writeString(world.resolve("profile-failure-test.json"), """
                        {"bots":[%s,%s]}
                        """.formatted(row(failureOwner, world, a, UUID.fromString("00000000-0000-8000-8000-000000000018"), "MB-Alpha", camp),
                                row(failureOwner, world, b, UUID.fromString("00000000-0000-8000-8000-000000000019"), "MB-Beta", camp.east(2))));
                return SessionFixture.prepareSession(config, world);
            } catch (IOException failure) {
                throw new AssertionError(failure);
            }
        });
        // Drive this manager's boundaries explicitly. The world continues ticking while the worker runs.
        fixture.whenReady(test, loaded, manager -> {
            manager.registry().setLimit(failureOwner, 2).toCompletableFuture().join();
            manager.join(failureOwner, a);
            test.startSequence().thenWaitUntil(() -> test.assertTrue(manager.body(a).isPresent(), "Joining first"))
                    .thenExecute(() -> manager.join(failureOwner, b))
                    .thenWaitUntil(() -> test.assertTrue(manager.body(b).isPresent(), "Joining second"))
                    .thenExecuteAfter(4, () -> {
                        var alpha = manager.body(a).orElseThrow();
                        var beta = manager.body(b).orElseThrow();
                        var first = manager.task(a).orElseThrow();
                        var second = manager.task(b).orElseThrow();
                        var follow = new Step("follow", "owner", 0);
                        manager.runner().issue(failureOwner, a, follow);
                        manager.runner().issue(failureOwner, b, follow);
                        var ticket = first.active().orElseThrow();
                        var other = second.active().orElseThrow();
                        test.assertTrue(manager.guard().allow(ticket, camp.south(), "move"), "Safe input refused");
                        ActionDriver.walk(alpha, new Vec3(0, 0, 1), 0.4f, false);
                        manager.updateDisplays();
                        test.assertValueEqual(alpha.getDisplayName().getString(), "MB-Alpha", "Initial name");
                        // Commit one edit, fail the next, then retire before another display poll.
                        manager.registry().rename(failureOwner, a, "SavedAlpha");
                        fixture.awaitProfiles();
                        var done = fixture.failProfileWrite(test, () -> manager.registry().rename(failureOwner, a, "LostAlpha"));
                        test.startSequence().thenWaitUntil(() -> test.assertTrue(done.isDone(), "Profile writer"))
                                .thenExecute(() -> {
                                    test.assertFalse(done.isCompletedExceptionally(), "Write fixture error");
                                    test.assertTrue(manager.body(a).orElse(null) == alpha && manager.body(b).orElse(null) == beta,
                                            "Profile worker changed actor authorization between server boundaries");
                                    denied(test, () -> manager.registry().rename(failureOwner, b, "AnotherName"));
                                    manager.guard().tick(a);
                                    manager.guard().beforeInput(a, alpha);
                                    manager.onDamage(beta);
                                    manager.tick();
                                    manager.endTick();
                                    denied(test, () -> manager.registry().resolve(failureOwner, "all"));
                                    var left = Component.translatable("multiplayer.player.left",
                                            Component.literal("SavedAlpha")).getString();
                                    test.assertTrue(observer.chat.contains(left), "Wrong departure name " + observer.chat);
                                    test.assertValueEqual(alpha.getDisplayName().getString(), "SavedAlpha", "Retired name");
                                    denied(test, () -> manager.registry().resolve(failureOwner, "SavedAlpha"));
                                    test.assertTrue(!first.isCurrent(ticket) && !second.isCurrent(other) && alpha.zza == 0
                                            && beta.zza == 0 && manager.reservations().size() == 0, "Stale work survived failure");
                                    test.assertTrue(manager.state(a) == SessionManager.State.OFFLINE
                                            && manager.state(b) == SessionManager.State.OFFLINE && count(server, alpha.getUUID()) == 0
                                            && count(server, beta.getUUID()) == 0, "Failed profile left a live body");
                                    manager.tick();
                                    manager.endTick();
                                }).thenSucceed();
                    });
        });
    }

    private static void revokeWhileOwnerPresent(GameTestHelper test, SessionManager manager,
                                                 ServerPlayer owner, BlockPos camp) {
        var server = owner.level().getServer();
        var arrival = connect(server, UUID.randomUUID(), "NewPlayer", camp.north());
        try {
            denied(test, () -> manager.registry().binding(OWNER, REVOKED));
            manager.tick();
            test.assertValueEqual(count(server, REVOKED_BODY), 0L, "Revoked bodies");
            test.assertValueEqual(manager.state(REVOKED), SessionManager.State.OFFLINE, "After revocation");
            test.assertTrue(server.getPlayerList().getPlayer(OWNER) == owner
                    && server.getPlayerList().getPlayer(arrival.getUUID()) == arrival, "Removed unrelated player");
        } finally {
            disconnect(arrival);
        }
    }

    private static SessionManager.Prepared prepare(Path world, Path playerData, BlockPos camp) {
        try {
            var existing = UUID.fromString("00000000-0000-8000-8000-000000000013");
            Files.createFile(playerData.resolve(existing + ".dat"));
            // Pin the three valid members before simulating a later malformed administrator edit.
            // An invalid first import deliberately leaves every new identity for this owner frozen.
            var path = Files.writeString(world.resolve("session-test.json"), """
                    {"bots":[%s,%s,%s]}
                    """.formatted(row(OWNER, world, FIRST, FIRST_BODY, "MB-First", camp),
                            row(OWNER, world, LATE, LATE_BODY, "MB-Late", camp),
                            row(OWNER, world, REVOKED, REVOKED_BODY, "MB-Revoked", camp)));
            try (var checked = SessionFixture.prepareSession(path, world)) {
                // Closing the worker snapshot releases its world lock.
            }
            var config = Files.writeString(path, """
                    {"bots":[%s,%s,%s,%s,%s,%s]}
                    """.formatted(row(OWNER, world, FIRST, FIRST_BODY, "MB-First", camp),
                            row(OWNER, world, LATE, LATE_BODY, "MB-Late", camp),
                            row(OWNER, world, REVOKED, REVOKED_BODY, "MB-Revoked", camp),
                            row(OWNER, world, new BotId(UUID.fromString("00000000-0000-4000-8000-000000000013")),
                                    existing, "MB-Existing", camp),
                            row(OWNER, world, new BotId(UUID.randomUUID()), UUID.randomUUID(), "MB-RealId", camp),
                            row(OWNER, world, new BotId(UUID.fromString("00000000-0000-4000-8000-000000000014")),
                                    UUID.fromString("00000000-0000-8000-8000-000000000014"), "RealName", camp)));
            return SessionFixture.prepareSession(config, world);
        } catch (IOException ex) {
            throw new AssertionError(ex);
        }
    }

    private static String row(UUID owner, Path world, BotId id, UUID body, String name, BlockPos camp) {
        return """
                {"world":"%s","id":"%s","owner":"%s","body":"%s","name":"%s",
                 "camp":{"dimension":"minecraft:overworld","x":%d,"y":%d,"z":%d}}
                """.formatted(world.getFileName(), id.value(), owner, body, name, camp.getX(), camp.getY(), camp.getZ());
    }

    private static ServerPlayer connect(MinecraftServer server, UUID id, String name, BlockPos pos) {
        var profile = new GameProfile(id, name);
        var player = new ServerPlayer(server, server.overworld(), profile, ClientInformation.createDefault());
        player.snapTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0, 0);
        server.getPlayerList().placeNewPlayer(new FakeClientConnection(PacketFlow.SERVERBOUND), player,
                CommonListenerCookie.createInitial(profile, false));
        player.setGameMode(GameType.SURVIVAL);
        return player;
    }

    private static void assertCarpetDenied(GameTestHelper test, ServerPlayer guest) {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        PlayerCommand.register(dispatcher, GameTestCommands.validationContext(test));
        try {
            var source = guest.createCommandSourceStack();
            if (dispatcher.getRoot().getChild("player").canUse(source)) {
                test.assertValueEqual(dispatcher.execute("player MB-First kill", source), 0, "Carpet guest");
            }
            // Verify the per-body guard even when Carpet would normally grant access.
            var console = guest.level().getServer().createCommandSourceStack();
            test.assertValueEqual(dispatcher.execute("player MB-First kill", console), 0, "Carpet kill");
            test.assertValueEqual(dispatcher.execute("player mb-first move forward", console), 0, "Carpet movement");
        } catch (CommandSyntaxException ex) {
            throw new AssertionError(ex);
        }
    }

    private static void assertOfflineDenied(GameTestHelper test, MinecraftServer server) {
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        PlayerCommand.register(dispatcher, GameTestCommands.validationContext(test));
        try {
            var console = server.createCommandSourceStack();
            test.assertValueEqual(dispatcher.execute("player MB-FIRST spawn", console), 0, "Offline name");
            test.assertValueEqual(dispatcher.execute("player " + FIRST_BODY + " spawn", console), 0, "Offline UUID");
        } catch (CommandSyntaxException ex) {
            throw new AssertionError(ex);
        }
    }

    private static void denied(GameTestHelper test, Runnable request) {
        try {
            request.run();
        } catch (IllegalArgumentException denied) {
            return;
        }
        test.fail(Component.literal("Unexpected authorization"));
    }

    private static long count(MinecraftServer server, UUID id) {
        return server.getPlayerList().getPlayers().stream().filter(p -> p.getUUID().equals(id)).count();
    }

    private static void disconnect(ServerPlayer player) {
        player.connection.onDisconnect(new DisconnectionDetails(Component.literal("Test logout")));
    }
}
