package dev.minebot;

import dev.minebot.bot.BotId;
import dev.minebot.bot.ProfileStore;
import dev.minebot.bot.SessionManager;
import dev.minebot.bot.SurvivalRestore;
import java.io.IOException;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.gametest.framework.GameTestTicker;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

/** Release only resources owned by this test, including on assertion failure or timeout. */
final class SessionFixture implements GameTestListener {
    @FunctionalInterface
    interface Preparation {
        SessionManager.Prepared open() throws IOException;
    }

    static SessionManager.Prepared prepareSession(Path config, Path world) throws IOException {
        return afterClose(() -> SessionManager.prepare(config, world));
    }

    /** IO worker only. Exclusive environments share a save. The previous manager drains its
     * final writes asynchronously, so its profile lock can briefly outlive the last game tick. */
    static SessionManager.Prepared afterClose(Preparation preparation) throws IOException {
        long start = System.nanoTime();
        while (true) {
            try {
                return preparation.open();
            } catch (IOException failure) {
                if (!(failure.getCause() instanceof OverlappingFileLockException)
                        || !"World profiles already open".equals(failure.getMessage())
                        || System.nanoTime() - start >= TimeUnit.SECONDS.toNanos(2)) throw failure;
                try {
                    Thread.sleep(10);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    failure.addSuppressed(interrupted);
                    throw failure;
                }
            }
        }
    }

    private final UUID ownerId;
    private final GameTestInfo info;
    private final Collection<?> activeTests;
    private CompletableFuture<?> waiting;
    private SessionManager manager;
    private Runnable cleanup;

    SessionFixture(GameTestHelper test, ServerPlayer owner) throws ReflectiveOperationException {
        ownerId = owner.getUUID();
        // The embedded connection bypasses the login exchange. Use an actual temporary allowlist entry.
        var whitelist = test.getLevel().getServer().getPlayerList().getWhiteList();
        boolean fresh = !whitelist.isWhiteListed(owner.nameAndId());
        if (fresh) whitelist.add(new net.minecraft.server.players.UserWhiteListEntry(owner.nameAndId()));
        cleanup = () -> {
            if (fresh) whitelist.remove(owner.nameAndId());
            if (owner.level().getServer().getPlayerList().getPlayer(owner.getUUID()) == owner)
                owner.connection.onDisconnect(new DisconnectionDetails(Component.literal("Test logout")));
        };
        // 26.4 runBeforeTestEnd schedules a tick just before timeout, not a teardown callback.
        info = uniqueField(GameTestHelper.class, test, GameTestInfo.class);
        activeTests = uniqueField(GameTestTicker.class, GameTestTicker.SINGLETON, Collection.class);
        info.addListener(this);
        defer(this::resume);
    }

    // Minecraft's field names change on remapping. Fail if the type no longer identifies one field.
    private static <T> T uniqueField(Class<?> owner, Object instance, Class<T> type)
            throws ReflectiveOperationException {
        var fields = Arrays.stream(owner.getDeclaredFields()).filter(f -> f.getType() == type).toList();
        if (fields.size() != 1) throw new NoSuchFieldException(owner.getName() + " expected one " + type.getName());
        var field = fields.getFirst();
        field.setAccessible(true);
        return type.cast(field.get(instance));
    }

    void whenReady(GameTestHelper test, CompletableFuture<SessionManager.Prepared> loading,
                   Consumer<SessionManager> start) {
        whenReady(test, loading, this::runAdmission, start);
    }

    void runAdmission(Runnable check) {
        await("Session admission", CompletableFuture.runAsync(check, Thread::startVirtualThread));
    }

    // Follow-on commands in the same fixture step require the new selector to be durable.
    void awaitProfiles() {
        try {
            var data = uniqueField(SessionManager.class, manager, SessionManager.Prepared.class);
            var profiles = uniqueField(SessionManager.Prepared.class, data, ProfileStore.class);
            // Unlike await(), this test step continues in the same tick. Only the IO worker is needed.
            profiles.flush().orTimeout(2, TimeUnit.SECONDS).join();
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    /** Hold just the profile writer until the command has returned, then fail its real temp-file open.
     * Remove our own empty marker before this shared GameTest world can run the next fixture. */
    CompletableFuture<Void> failProfileWrite(GameTestHelper test, Runnable command) {
        try {
            var data = SessionManager.class.getDeclaredField("data");
            var store = SessionManager.Prepared.class.getDeclaredField("profiles");
            var writer = ProfileStore.class.getDeclaredField("writer");
            data.setAccessible(true);
            store.setAccessible(true);
            writer.setAccessible(true);
            var profiles = (ProfileStore) store.get(data.get(manager));
            var server = test.getLevel().getServer();
            var marker = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                    .resolve("minebot/profiles.json.tmp");
            var gate = new CompletableFuture<Boolean>();
            var blocked = CompletableFuture.runAsync(() -> {
                if (!gate.join()) return;
                try {
                    Files.createDirectory(marker);
                } catch (IOException failure) {
                    throw new AssertionError(failure);
                }
            }, (Executor) writer.get(profiles));
            try {
                command.run();
                var write = profiles.flush();
                test.assertFalse(write.isDone(), "Expected a queued write");
                var done = write.<Void>handleAsync((ignored, failure) -> {
                    blocked.join();
                    try {
                        Files.delete(marker);
                    } catch (IOException cleanup) {
                        throw new AssertionError(cleanup);
                    }
                    if (failure == null || !profiles.writeFailed()) throw new AssertionError("Expected a failed save");
                    return null;
                });
                gate.complete(true);
                await("Profile failure", done);
                return done;
            } finally {
                gate.complete(false);
            }
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    void whenReady(GameTestHelper test, CompletableFuture<SessionManager.Prepared> loading,
                   Executor admissions, Consumer<SessionManager> start) {
        var server = test.getLevel().getServer();
        prepare(test, loading, data -> data.bind(server, admissions), SessionManager::stop, start);
    }

    void whenActive(GameTestHelper test, CompletableFuture<SessionManager.Prepared> loading,
                    Consumer<SessionManager> start) {
        var server = test.getLevel().getServer();
        prepare(test, loading, data -> MineBot.activate(server, data), ignored -> MineBot.deactivate(server), start);
    }

    private void prepare(GameTestHelper test, CompletableFuture<SessionManager.Prepared> loading,
                         Function<SessionManager.Prepared, SessionManager> bind,
                         Consumer<SessionManager> stop, Consumer<SessionManager> start) {
        defer(() -> {
            if (manager == null) loading.thenAcceptAsync(SessionManager.Prepared::close);
            else stop.accept(manager);
        });
        await("Session configuration", loading);
        test.startSequence().thenWaitUntil(() -> test.assertTrue(waiting == null && loading.isDone(), "Loading"))
                .thenExecute(() -> {
                    if (loading.isCompletedExceptionally()) {
                        info.fail(Component.literal(loading.isCancelled() ? "Session configuration cancelled"
                                : "Session configuration failed: " + loading.exceptionNow()));
                        return;
                    }
                    manager = bind.apply(loading.resultNow());
                    start.accept(manager);
                });
    }

    // MineBot.activate owns the executor. Observe only the real admission, never tracking or logout.
    void joinActive(BotId id) { joinActive(ownerId, id); }

    void joinActive(UUID ownerId, BotId id) {
        manager.join(ownerId, id);
        if (manager.state(id) != SessionManager.State.JOINING) return;
        try {
            var sessions = SessionManager.class.getDeclaredField("sessions");
            sessions.setAccessible(true);
            var session = ((Map<?, ?>) sessions.get(manager)).get(id);
            var restore = session.getClass().getDeclaredField("restore");
            restore.setAccessible(true);
            await("Admission for " + id, ((SurvivalRestore) restore.get(session)).admission());
        } catch (ReflectiveOperationException failure) {
            info.fail(Component.literal("Cannot observe admission for " + id + ": " + failure));
        }
    }

    // A test-only, nonpersistent ticket. Moving a player must not move the course's own tickets.
    private static final TicketType COURSE = new TicketType(TicketType.NO_TIMEOUT,
            TicketType.FLAG_LOADING | TicketType.FLAG_SIMULATION | TicketType.FLAG_KEEP_DIMENSION_ACTIVE);

    /** Courses extend past the empty structure. Item drops and falling sand need ticking at
     * level 31, two levels beyond the loading-only FULL threshold of 33. */
    GameTestSequence loadCourse(GameTestHelper test, BlockPos min, BlockPos max) {
        var setup = test.startSequence();
        var chunks = info.getLevel().getChunkSource();
        for (int x = min.getX() >> 4; x <= max.getX() >> 4; x++)
            for (int z = min.getZ() >> 4; z <= max.getZ() >> 4; z++) {
                var chunk = new ChunkPos(x, z);
                setup.thenExecuteAfter(1, () -> {
                    defer(() -> chunks.removeTicketWithRadius(COURSE, chunk, 2));
                    await("Course " + chunk, chunks.addTicketAndLoadWithRadius(COURSE, chunk, 2));
                }).thenWaitUntil(() -> test.assertTrue(info.getLevel().areEntitiesActuallyLoadedAndTicking(chunk),
                        "Course not ticking at " + chunk));
            }
        return setup;
    }

    void loadChunk(ChunkPos pos) {
        var chunks = info.getLevel().getChunkSource();
        defer(() -> chunks.removeTicketWithRadius(TicketType.PLAYER_LOADING, pos, 0));
        await("Chunk " + pos, chunks.addTicketAndLoadWithRadius(TicketType.PLAYER_LOADING, pos, 0));
    }

    // Headless ticks can exhaust a test in milliseconds. While frozen, 26.4 still drains
    // server tasks and chunk work. Never pause for an event that needs a player or world tick.
    void await(String phase, CompletableFuture<?> work) {
        var server = info.getLevel().getServer();
        var clock = server.tickRateManager();
        if (!(server instanceof GameTestServer) || activeTests.size() != 1 || !activeTests.contains(info)
                || clock.isFrozen() || clock.isSteppingForward() || clock.isSprinting()) return;
        if (work.state() == Future.State.SUCCESS) return;
        var token = work.copy().orTimeout(10, TimeUnit.SECONDS);
        waiting = token;
        clock.setFrozen(true);
        token.whenCompleteAsync((ignored, failure) -> {
            if (waiting != token) return;
            resume();
            if (failure != null) info.fail(Component.literal(phase + " failed: " + failure));
        }, server);
    }

    private void resume() {
        if (waiting == null) return;
        waiting = null;
        var clock = info.getLevel().getServer().tickRateManager();
        if (clock.isFrozen() && !clock.isSteppingForward() && !clock.isSprinting()) clock.setFrozen(false);
    }

    void defer(Runnable action) {
        var previous = cleanup;
        cleanup = () -> {
            try {
                action.run();
            } finally {
                previous.run();
            }
        };
    }

    @Override public void testFailed(GameTestInfo info, GameTestRunner runner) { cleanup.run(); }
    @Override public void testPassed(GameTestInfo info, GameTestRunner runner) { cleanup.run(); }
    @Override public void testStructureLoaded(GameTestInfo info) {}
    @Override public void testAddedForRerun(GameTestInfo info, GameTestInfo next, GameTestRunner runner) {}
}
