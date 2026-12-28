package dev.minebot.bot;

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
    private final ArrayList<String> messages = new ArrayList<>();
    private final TaskSlot slot = new TaskSlot(new BotId(UUID.randomUUID()), () -> {});
    private final LocalModel<Object> model = new LocalModel<>(ModelClient.disabled(), s -> s == current,
            (s, message) -> messages.add(message), () -> slot.pending().ifPresent(slot::reject));

    private ModelClient client(int limit) {
        return ModelClient.local(owner, "https://127.0.0.1/v1/chat/completions", "test", "dummy", limit);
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
