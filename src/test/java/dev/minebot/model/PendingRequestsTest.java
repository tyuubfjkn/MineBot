package dev.minebot.model;

import static org.junit.jupiter.api.Assertions.*;

import dev.minebot.bot.BotId;
import dev.minebot.command.Envelope;
import dev.minebot.metrics.RunStats;
import dev.minebot.model.ModelClient.Kind;
import dev.minebot.task.Step;
import dev.minebot.task.TaskSlot;
import dev.minebot.task.Ticket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;

class PendingRequestsTest implements PendingRequests.Access {
    private static final UUID OWNER = UUID.randomUUID();
    private static final BotId ID = new BotId(UUID.randomUUID());
    private IntentInput input = IntentInput.from(new Envelope("Scout", "Please follow me."), null);
    private static final String FOLLOW = """
            {"plans":{"b1":[{"action":"follow","target":"owner","count":0}]}}""";
    private record Attempt(UUID request, long deadline, CompletableFuture<String> reply) {}
    private final List<Attempt> sent = new ArrayList<>();
    private final List<Ticket> installed = new ArrayList<>();
    private final List<String> notices = new ArrayList<>();
    private final RunStats stats = new RunStats();
    private final PendingRequests requests = new PendingRequests(this, this::millis, stats);
    private TaskSlot slot = new TaskSlot(ID, () -> {}, t -> {}, stats);
    private UUID authority = OWNER;
    private CompletableFuture<String> immediate;
    private boolean original = true;
    private long now;
    private long ownershipCheckMs;
    private int lifetimeMs;

    private long millis() { return now; }
    @Override public int lifetimeMs() { return lifetimeMs; }
    @Override public UUID owner(BotId bot) {
        assertEquals(ID, bot);
        now += ownershipCheckMs;
        return authority;
    }
    @Override public List<BotId> resolve(UUID owner, String selector) {
        assertEquals("Scout", selector);
        return List.of(ID);
    }
    @Override public TaskSlot task(BotId bot) { assertEquals(ID, bot); return slot; }
    @Override public boolean originalTarget(Ticket ticket, Step pointed) { return original; }
    @Override public void tell(BotId bot, String message) { assertEquals(ID, bot); notices.add(message); }
    @Override public CompletionStage<String> submit(UUID owner, UUID request, IntentInput input) {
        assertEquals(OWNER, owner);
        assertSame(this.input, input);
        var reply = immediate != null ? immediate : new CompletableFuture<String>();
        sent.add(new Attempt(request, now + 60_000, reply));
        return reply;
    }
    @Override public boolean install(Ticket ticket, List<Step> plan) {
        assertEquals(List.of(new Step("follow", "owner", 0)), plan);
        installed.add(ticket);
        assertTrue(slot.accept(ticket, plan));
        return true;
    }

    private Ticket order() {
        var ticket = slot.begin(UUID.randomUUID());
        requests.start(Map.of(ID, ticket), input);
        return ticket;
    }

    /** Simulate the transport's own full-body deadline, including a fresh budget for each attempt. */
    private void advance(long ms) {
        now += ms;
        var attempt = sent.getLast();
        if (now >= attempt.deadline) attempt.reply.completeExceptionally(new ModelClient.Failure(Kind.TIMEOUT));
        requests.tick();
    }

    @Test void immediateBusyRejectsOnceWithoutLeavingAnOrderOrASecondNotice() {
        immediate = CompletableFuture.failedFuture(new ModelClient.Failure(Kind.BUSY));
        var rejected = assertThrows(IllegalArgumentException.class, this::order);
        assertTrue(rejected.getMessage().contains("Service busy."));
        assertTrue(slot.pending().isEmpty());
        assertEquals(" · Service busy.", requests.status(slot));
        var failed = new RunStats.Counts(1, 0, 1, 0, 0, 0, 0);
        assertEquals(failed, stats.snapshot().requests());
        assertEquals(failed, stats.snapshot().orders());
        requests.tick();
        requests.finish(sent.getFirst().request(), FOLLOW);
        slot.stop();
        assertEquals(failed, stats.snapshot().requests());
        assertEquals(failed, stats.snapshot().orders());
        assertTrue(notices.isEmpty());
        assertTrue(installed.isEmpty());
        assertEquals(1, sent.size());
    }

    @Test void otherImmediateCompletionsStillWaitForTheServerTick() {
        immediate = CompletableFuture.completedFuture(FOLLOW);
        var follow = order();
        assertEquals(follow, slot.pending().orElseThrow());
        assertTrue(installed.isEmpty());
        requests.tick();
        assertTrue(slot.isCurrent(follow));
        immediate = CompletableFuture.failedFuture(new ModelClient.Failure(Kind.BUDGET));
        var second = order();
        assertEquals(second, slot.pending().orElseThrow());
        assertTrue(notices.isEmpty());
        requests.tick();
        assertTrue(slot.isCurrent(follow));
        assertTrue(slot.pending().isEmpty());
        assertEquals(" · Request allowance unavailable.", requests.status(slot));
    }

    @Test void acceptSlowOnce() {
        for (int seconds : List.of(3, 8, 20, 55)) {
            var ticket = order();
            advance(seconds * 1000L);
            assertTrue(requests.status(slot).contains(seconds + "s"));
            assertEquals(ticket, slot.pending().orElseThrow());
            sent.getLast().reply.complete(FOLLOW);
            assertFalse(slot.isCurrent(ticket));
            requests.tick();
            requests.finish(ticket.requestId(), FOLLOW);
            assertTrue(slot.isCurrent(ticket));
        }
        int completedSlow = installed.size();
        assertEquals(4, completedSlow);
        assertEquals(4, sent.size());
        var old = order();
        advance(8_000);
        slot.stop();
        assertTrue(sent.getLast().reply.isCancelled());
        requests.finish(old.requestId(), FOLLOW);
        int afterStop = installed.size() - completedSlow;
        assertEquals(0, afterStop);

        var retry = order();
        sent.getLast().reply.completeExceptionally(new ModelClient.Failure(Kind.TEMPORARY));
        requests.tick();
        assertEquals(retry.requestId(), sent.getLast().request);
        assertEquals(7, sent.size());
        sent.getLast().reply.complete(FOLLOW);
        requests.tick();
        requests.finish(retry.requestId(), FOLLOW);
        int firstValidExecution = installed.size() - completedSlow;
        assertEquals(1, firstValidExecution);
    }

    @Test void noResponseReleasesAfterOneRetryAndLeavesWorkingFollowAlone() {
        var follow = order();
        sent.getLast().reply.complete(FOLLOW);
        requests.tick();
        var next = order();
        advance(59_999);
        assertTrue(slot.isCurrent(follow));
        assertEquals(2, sent.size());
        advance(1);
        assertEquals(3, sent.size());
        assertEquals(next.requestId(), sent.getLast().request);
        assertTrue(requests.status(slot).contains("60s"));
        advance(60_000);
        advance(60_000);
        assertEquals(3, sent.size());
        assertTrue(slot.pending().isEmpty());
        assertTrue(slot.isCurrent(follow));
        assertEquals(1, notices.size());
        assertTrue(notices.getFirst().contains("/minebot command follow <name>"));
        assertTrue(requests.status(slot).contains("timed out"));
        assertTrue(notices.getFirst().contains("timed out"));
        var s = stats.snapshot();
        for (var counts : List.of(s.orders(), s.requests())) {
            assertEquals(2, counts.attempts());
            assertEquals(1, counts.failures());
            assertEquals(1, counts.timeouts());
        }
        assertEquals(1, s.requests().successes());
        assertEquals(1, s.orders().pending());
        assertEquals(1, s.modelNanos().total());
    }

    @Test void localResponseMayArriveAt55SecondsButExpiresInAPausedMailbox() {
        lifetimeMs = 60_000;
        var follow = order();
        advance(55_000);
        sent.getLast().reply.complete(FOLLOW);
        requests.tick();
        assertTrue(slot.isCurrent(follow));
        var late = order();
        now += 2_000;
        sent.getLast().reply.complete(FOLLOW);
        now += 120_000;
        requests.tick();
        requests.finish(late.requestId(), FOLLOW);
        assertEquals(List.of(follow), installed);
        assertTrue(slot.isCurrent(follow));
        assertTrue(slot.pending().isEmpty());
        assertEquals(1, stats.snapshot().requests().timeouts());
        assertEquals(1, stats.snapshot().orders().timeouts());
        assertEquals(1, notices.size());
        assertTrue(notices.getFirst().contains("timed out"));
    }

    @Test void localRetryCannotSpendAgainAfterPause() {
        lifetimeMs = 60_000;
        order();
        now += 2_000;
        sent.getLast().reply.completeExceptionally(new ModelClient.Failure(Kind.TEMPORARY));
        now += 120_000;
        requests.tick();
        assertEquals(1, sent.size());
        assertTrue(slot.pending().isEmpty());
        assertEquals(1, stats.snapshot().requests().timeouts());
    }

    @Test void eachValidLocalAttemptGetsItsOwnMinuteAndStatusShowsTotalElapsed() {
        lifetimeMs = 60_000;
        var retry = order();
        now += 50_000;
        sent.getLast().reply.completeExceptionally(new ModelClient.Failure(Kind.TEMPORARY));
        requests.tick();
        assertEquals(2, sent.size());
        now += 55_000;
        assertTrue(requests.status(slot).contains("105s"));
        sent.getLast().reply.complete(FOLLOW);
        requests.tick();
        assertTrue(slot.isCurrent(retry));
        assertEquals(List.of(retry), installed);

        var next = order();
        now += 55_000;
        sent.getLast().reply.completeExceptionally(new ModelClient.Failure(Kind.CONNECTION));
        requests.tick();
        assertEquals(4, sent.size());
        assertEquals(next.requestId(), sent.getLast().request);
        now += 5_000;
        sent.getLast().reply.complete(FOLLOW);
        now += 55_000;
        requests.tick();
        assertEquals(List.of(retry), installed);
        assertTrue(slot.pending().isEmpty());
        assertEquals(1, stats.snapshot().requests().timeouts());
    }

    @Test void localExpiryCancelsUnfinishedTransportAndRejectsDirectDelivery() {
        lifetimeMs = 60_000;
        order();
        now += 60_000;
        requests.tick();
        assertTrue(sent.getLast().reply.isCancelled());
        assertTrue(slot.pending().isEmpty());
        var stale = order();
        now += 60_000;
        requests.finish(stale.requestId(), FOLLOW);
        assertTrue(installed.isEmpty());
        assertTrue(slot.pending().isEmpty());
        assertEquals(2, stats.snapshot().requests().timeouts());
    }

    @Test void expiryDuringRevalidationPreventsBothRetryAndDetachedInstallation() {
        lifetimeMs = 60_000;
        for (boolean temporary : List.of(true, false)) {
            ownershipCheckMs = 0;
            order();
            now += 59_999;
            ownershipCheckMs = 1;
            if (temporary) sent.getLast().reply.completeExceptionally(new ModelClient.Failure(Kind.TEMPORARY));
            else sent.getLast().reply.complete(FOLLOW);
            requests.tick();
            assertTrue(slot.pending().isEmpty());
            assertTrue(slot.active().isEmpty());
            assertTrue(slot.requestFailure().contains("timed out"));
        }
        assertEquals(2, sent.size());
        assertEquals(2, stats.snapshot().requests().timeouts());
        assertTrue(installed.isEmpty());
    }

    @Test void decodedRepliesCanStillFailOrAskForClarification() {
        for (String reply : List.of("invalid", FOLLOW.replace("follow", "clarify").replace("owner", "self"))) {
            order();
            sent.getLast().reply.complete(reply);
            requests.tick();
        }
        var s = stats.snapshot();
        for (var counts : List.of(s.orders(), s.requests())) {
            assertEquals(2, counts.attempts());
            assertEquals(2, counts.failures());
            assertEquals(1, counts.clarifications());
        }
        assertEquals(2, s.modelNanos().total());
        assertEquals(0, s.firstActionNanos().total());
        assertEquals(2, s.endNanos().total());
    }

    @Test void ownerSeesFailureReasonWithoutProviderDetails() {
        checkFailure(Kind.BUDGET, 1, "Request allowance unavailable.");
        checkFailure(Kind.RESPONSE, 1, "Unusable response.");
        checkFailure(Kind.CONNECTION, 2, "Request interrupted.");
        checkFailure(Kind.TEMPORARY, 2, "Service temporarily unavailable.");
        checkFailure(Kind.BUSY, 1, "Service busy.");
        checkFailure(Kind.AUTHENTICATION, 1, "Request failed.");
        checkFailure(Kind.RATE_LIMITED, 1, "Request failed.");

        order();
        sent.getLast().reply.completeExceptionally(new IllegalStateException("private provider detail"));
        requests.tick();
        assertEquals(" · Request failed.", requests.status(slot));
        assertFalse(notices.getLast().contains("private provider detail"));
    }

    private void checkFailure(Kind kind, int attempts, String reason) {
        int before = sent.size();
        int messages = notices.size();
        order();
        for (int i = 0; i < attempts; i++) {
            assertTrue(sent.getLast().reply.completeExceptionally(new ModelClient.Failure(kind)));
            requests.tick();
        }
        assertEquals(before + attempts, sent.size());
        assertEquals(messages + 1, notices.size());
        assertEquals(" · " + reason, requests.status(slot));
        assertEquals(reason + " Try a fixed command such as /minebot command follow <name> or /minebot command stop <name>.", notices.getLast());
    }

    @Test void noRetryForAuthBudgetBadDataOrObsoleteOrders() {
        for (var kind : Kind.values()) {
            if (kind == Kind.TIMEOUT || kind == Kind.TEMPORARY || kind == Kind.CONNECTION) continue;
            int previous = sent.size();
            order();
            sent.getLast().reply.completeExceptionally(new ModelClient.Failure(kind));
            requests.tick();
            assertEquals(previous + 1, sent.size());
            assertTrue(slot.pending().isEmpty());
        }
        for (String invalid : List.of("secret", FOLLOW.replace("follow", "deliver"),
                FOLLOW.replace("follow", "clarify").replace("owner", "self"))) {
            int previous = sent.size();
            order();
            sent.getLast().reply.complete(invalid);
            requests.tick();
            assertTrue(slot.pending().isEmpty());
            assertEquals(previous + 1, sent.size());
        }
        order();
        sent.getLast().reply.completeExceptionally(new ModelClient.Failure(Kind.CONNECTION));
        slot.waitHere();
        int count = sent.size();
        requests.tick();
        assertEquals(count, sent.size());
        assertTrue(installed.isEmpty());
        assertTrue(notices.stream().noneMatch(s -> s.contains("secret") || s.contains("AUTHENTICATION")));
    }

    @Test void changedOrderOrLifetimeCannotResumeAnOldPlan() {
        for (String action : List.of("mine_iron", "bridge", "deliver")) {
            var work = slot.begin(UUID.randomUUID());
            assertTrue(slot.accept(work, List.of(new Step(action, action.equals("deliver") ? "owner" : "pointed", 1))));
            var old = order();
            assertFalse(slot.isCurrent(work));
            sent.getLast().reply.complete(FOLLOW);
            var replacement = order();
            requests.tick();
            requests.finish(old.requestId(), FOLLOW);
            assertEquals(replacement, slot.pending().orElseThrow());
            sent.getLast().reply.completeExceptionally(new ModelClient.Failure(Kind.RESPONSE));
            requests.tick();
            assertTrue(slot.active().isEmpty());
        }
        order();
        slot = slot.transition("death");
        assertTrue(sent.getLast().reply.isCancelled());
        order();
        slot.close();
        assertTrue(sent.getLast().reply.isCancelled());
        slot = new TaskSlot(ID, () -> {});
        order();
        authority = UUID.randomUUID();
        sent.getLast().reply.complete(FOLLOW);
        requests.tick();
        assertTrue(slot.pending().isEmpty());
        assertTrue(installed.isEmpty());
    }

    @Test void noRetryAfterOriginalTargetLost() {
        input = IntentInput.from(new Envelope("Scout", "Mine three blocks from this iron vein."), null);
        order();
        original = false;
        sent.getLast().reply.completeExceptionally(new ModelClient.Failure(Kind.CONNECTION));
        requests.tick();
        assertEquals(1, sent.size());
        assertTrue(slot.pending().isEmpty());
        assertTrue(requests.status(slot).contains("target"));
    }
}
