package dev.minebot;

import dev.minebot.bot.SessionManager;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** Release only resources owned by this test, including on assertion failure or timeout. */
final class SessionFixture implements GameTestListener {
    private SessionManager manager;
    private Runnable cleanup;

    SessionFixture(GameTestHelper test, ServerPlayer owner) throws ReflectiveOperationException {
        cleanup = () -> {
            if (owner.level().getServer().getPlayerList().getPlayer(owner.getUUID()) == owner)
                owner.connection.onDisconnect(new DisconnectionDetails(Component.literal("Test logout")));
        };
        // 26.4 runBeforeTestEnd schedules a tick just before timeout, not a teardown callback.
        var field = GameTestHelper.class.getDeclaredField("testInfo");
        field.setAccessible(true);
        ((GameTestInfo) field.get(test)).addListener(this);
    }

    void whenReady(GameTestHelper test, CompletableFuture<SessionManager.Prepared> loading,
                   Consumer<SessionManager> start) {
        defer(() -> {
            if (manager != null) manager.stop();
            else loading.thenAcceptAsync(SessionManager.Prepared::close);
        });
        test.startSequence().thenWaitUntil(() -> test.assertTrue(loading.isDone(), "Loading"))
                .thenExecute(() -> {
                    manager = loading.join().bind(test.getLevel().getServer(), Thread::startVirtualThread);
                    start.accept(manager);
                });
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
