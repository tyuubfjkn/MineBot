package dev.minebot.bot;

import dev.minebot.model.Budget;
import dev.minebot.model.FakeEndpoint;
import dev.minebot.model.ModelClient;
import dev.minebot.model.WorkLimits;
import dev.minebot.model.WorldSummary;
import dev.minebot.task.Step;
import dev.minebot.task.TaskSlot;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LocalModelTest {
    private final UUID owner = UUID.randomUUID();
    private final Object session = new Object();
    private Object current = session;
    private Object connected = session;
    private final ArrayList<String> messages = new ArrayList<>();
    private final TaskSlot slot = new TaskSlot(new BotId(UUID.randomUUID()), () -> {});
    private final LocalModel<Object> model = new LocalModel<>(ModelClient.disabled(), s -> s == current, s -> s == connected,
            (s, message) -> messages.add(message), () -> slot.pending().ifPresent(slot::reject));

    private ModelClient client(int limit) {
        return ModelClient.local(owner, "https://127.0.0.1/v1/chat/completions", "test", "dummy", limit);
    }

    @Test void deathPausesAccessAndOldRepliesButKeepsTheOriginalBudget() {
        var budget = new Budget(3);
        try (var active = ModelClient.local(owner, "https://127.0.0.1/v1/chat/completions", "test", "dummy", budget)) {
            model.enable(session, CompletableFuture.completedFuture(active));
            model.tick();
            assertTrue(budget.tryAcquire(owner, UUID.randomUUID()));
            var old = slot.begin(UUID.randomUUID());
            current = null;
            model.pause(session);
            model.tick();
            assertFalse(model.client().allowed(owner));
            assertThrows(IllegalArgumentException.class, () -> model.test(session, owner));
            assertFalse(slot.accept(old, List.of(new Step("follow", "owner", 0))));
            var replacement = new Object();
            connected = current = replacement;
            // The panel can poll between the vanilla listener update and the next server tick.
            assertEquals("Off", model.status(owner));
            assertThrows(IllegalArgumentException.class, () -> model.test(replacement, owner));
            model.replace(new Object(), replacement);
            assertFalse(model.client().allowed(owner));
            model.replace(session, replacement);
            model.tick();
            assertSame(active, model.client());
            assertEquals(2, model.client().remaining());
            model.pause(session);
            assertSame(active, model.client(), "stale owner paused the replacement");
            assertEquals(1, messages.size());
        }
    }

    @Test void deathDuringSetupOrDisconnectDuringDeathCannotReviveAClient() {
        var late = new CompletableFuture<ModelClient>();
        model.enable(session, late);
        model.pause(session);
        try (var stale = client(2); var active = client(3)) {
            late.complete(stale);
            model.tick();
            assertFalse(stale.allowed(owner));
            assertTrue(messages.isEmpty());
            model.enable(session, CompletableFuture.completedFuture(active));
            model.tick();
            current = null;
            model.pause(session);
            connected = null;
            model.tick();
            connected = current = new Object();
            model.replace(session, current);
            assertFalse(active.allowed(owner));
            assertFalse(model.client().allowed(owner));
        }
    }

    @Test void twoReplacementsBeforeAuthorizationPreserveTheProviderAndItsRemainingBudget() {
        var budget = new Budget(5);
        try (var active = ModelClient.local(owner, "https://127.0.0.1/v1/chat/completions", "test", "dummy", budget)) {
            model.enable(session, CompletableFuture.completedFuture(active));
            model.tick();
            assertTrue(budget.tryAcquire(owner, UUID.randomUUID()));
            for (boolean waitOnSecondDeath : List.of(true, false)) {
                var first = current;
                var middle = new Object();
                var last = new Object();
                current = null;
                model.pause(first);
                // AFTER_RESPAWN precedes assigning listener.player. No command or probe may use this gap.
                model.replace(first, middle);
                connected = current = middle;
                assertFalse(model.client().allowed(owner));
                current = null;
                model.pause(middle);
                if (waitOnSecondDeath) model.tick();
                assertFalse(model.client().allowed(owner));
                model.replace(middle, last);
                connected = current = last;
                assertFalse(model.client().allowed(owner));
                model.tick();
                assertSame(active, model.client());
                assertEquals(4, model.client().remaining());
            }
            assertEquals(1, messages.size());
        }
    }

    @Test void busyProbeKeepsItsOwnReasonEvenWhenTalkFinishesBeforeTick(@TempDir Path temp) throws Exception {
        var gate = new CountDownLatch(1);
        try (var server = new FakeEndpoint(temp); var active = server.local(owner, 3)) {
            model.enable(session, CompletableFuture.completedFuture(active));
            model.tick();
            var ok = "{\"choices\":[{\"message\":{\"content\":\"{\\\"decision\\\":\\\"reply\\\",\\\"message\\\":\\\"OK\\\"}\"}}]}";
            server.reply(200, ok, null);
            assertTrue(active.testConnection(owner).toCompletableFuture().get(5, TimeUnit.SECONDS));
            var actor = new WorldSummary.Actor(20, 20, false, 0, 1, true, 0, 0, List.of());
            var role = new WorldSummary.Role(actor, "", "idle", 0, 0, 0, 0, 0);
            var summary = new WorldSummary("hello", List.of(), "", Map.of("b1", role), List.of(), List.of(),
                    WorkLimits.parse("hello"));
            server.reply(200, ok, gate);
            var talk = active.decide(owner, UUID.randomUUID(), summary);
            model.test(session, owner);
            gate.countDown();
            assertEquals("OK", talk.get(5, TimeUnit.SECONDS).message());
            model.tick();
            assertEquals(2, messages.size());
            var receipt = messages.getLast();
            assertTrue(receipt.contains("busy") && !receipt.contains("succeeded"), receipt);
            assertEquals(1, active.remaining());
        } finally {
            gate.countDown();
        }
    }

    @Test void lateSetupCannotReviveAfterDisableOrReplace() {
        var late = new CompletableFuture<ModelClient>();
        model.enable(session, late);
        model.disable();
        try (var stale = client(2); var fresh = client(5)) {
            model.enable(session, CompletableFuture.completedFuture(fresh));
            late.complete(stale);
            model.tick();
            assertFalse(stale.allowed(owner));
            assertSame(fresh, model.client());
            assertEquals(5, model.client().remaining());
            assertEquals(1, messages.size());
            var pending = slot.begin(UUID.randomUUID());
            model.enable(session, new CompletableFuture<>());
            assertFalse(fresh.allowed(owner));
            assertFalse(model.client().allowed(owner));
            assertTrue(slot.pending().isEmpty());
            assertFalse(slot.accept(pending, List.of(new Step("follow", "owner", 0))));
            model.disable();
        }
    }

    @Test void lostOriginalSessionCancelsOpeningWithoutAReceipt() {
        var opening = new CompletableFuture<ModelClient>();
        model.enable(session, opening);
        current = new Object();
        try (var stale = client(4)) {
            opening.complete(stale);
            model.tick();
            assertFalse(stale.allowed(owner));
            assertTrue(messages.isEmpty());
            assertFalse(model.client().allowed(owner));
        }
    }

    @Test void errorsNeverExposeInputAndAnActiveClientIsRetiredOnLoss() {
        model.enable(session, CompletableFuture.failedFuture(new IllegalArgumentException("private config")));
        model.tick();
        assertEquals(1, messages.size());
        assertFalse(messages.getFirst().contains("private config"));
        try (var active = client(3)) {
            model.enable(session, CompletableFuture.completedFuture(active));
            model.tick();
            assertTrue(model.client().allowed(owner));
            current = null;
            model.tick();
            assertFalse(active.allowed(owner));
        }
    }
}
