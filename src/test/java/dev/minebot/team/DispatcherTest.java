package dev.minebot.team;

import static org.junit.jupiter.api.Assertions.*;

import dev.minebot.bot.BotId;
import dev.minebot.command.Envelope;
import dev.minebot.model.IntentInput;
import dev.minebot.model.TeamHarness;
import dev.minebot.task.TaskSlot;
import dev.minebot.task.Ticket;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DispatcherTest {
    private static final BotId MINER = new BotId(UUID.randomUUID());
    private static final BotId NOVA = new BotId(UUID.randomUUID());
    private static final IntentInput ORDER = IntentInput.from(new Envelope("MineBot,Nova",
            "MineBot, mine the iron block I'm pointing at. Nova, follow me."));
    private static final String PLAN = """
            {"plans":{"b2":[{"action":"follow","target":"owner","count":0}],
                      "b1":[{"action":"mine_iron","target":"pointed","count":1}]}}""";
    private final TeamHarness team = new TeamHarness();
    private final TaskSlot miner = new TaskSlot(MINER, () -> {}, t -> {}, team.stats);
    private final TaskSlot nova = new TaskSlot(NOVA, () -> {}, t -> {}, team.stats);
    private final UUID request = UUID.randomUUID();

    DispatcherTest() {
        var owner = UUID.randomUUID();
        team.names.put("MineBot", MINER);
        team.names.put("Nova", NOVA);
        team.slots.put(MINER, miner);
        team.slots.put(NOVA, nova);
        team.owners.put(MINER, owner);
        team.owners.put(NOVA, owner);
    }

    private Ticket order() {
        var tickets = new LinkedHashMap<BotId, Ticket>();
        tickets.put(MINER, miner.begin(request));
        tickets.put(NOVA, nova.begin(request));
        team.requests.start(tickets, ORDER);
        return tickets.get(NOVA);
    }

    @Test void stopOneKeepOther() {
        var ticket = order();
        miner.stop();
        assertTrue(team.attempts.getFirst().reply().complete(PLAN));
        team.requests.tick();
        team.requests.finish(request, PLAN);
        int calls = team.attempts.size();
        long mineBotRuns = team.installs.stream().filter(t -> t.bot().equals(MINER)).count();
        long novaRuns = team.installs.stream().filter(t -> t.bot().equals(NOVA)).count();
        assertEquals(1, calls);
        assertEquals(0, mineBotRuns);
        assertEquals(1, novaRuns);
        assertTrue(nova.isCurrent(ticket));
        assertEquals("follow", nova.plan().getFirst().action());
        nova.stop();
        team.requests.finish(request, PLAN);
        assertTrue(nova.active().isEmpty());
    }

    @Test void oneRetryKeepsOriginalRoleNumbers() {
        var ticket = order();
        miner.waitHere();
        team.attempts.getFirst().unavailable();
        team.requests.tick();
        assertEquals(2, team.attempts.size());
        assertEquals(1, team.stats.snapshot().requests().pending());
        var retry = team.attempts.getLast();
        assertEquals(request, retry.id());
        assertSame(ORDER, retry.input());
        retry.reply().complete(PLAN);
        team.requests.tick();
        team.requests.finish(request, PLAN);
        assertEquals(List.of(ticket), team.installs);
        assertTrue(miner.held());
        var s = team.stats.snapshot();
        assertEquals(1, s.requests().attempts());
        assertEquals(1, s.requests().successes());
        assertEquals(2, s.orders().attempts());
        assertEquals(1, s.orders().cancellations());
        assertEquals(1, s.orders().pending());
        assertEquals(1, s.modelNanos().total());
    }

    @Test void onlyLastRetirementCancelsTransport() {
        order();
        var reply = team.attempts.getFirst().reply();
        var replacement = nova.begin(UUID.randomUUID());
        assertFalse(reply.isDone());
        miner.close();
        assertTrue(reply.isCancelled());
        team.requests.finish(request, PLAN);
        assertTrue(team.installs.isEmpty());
        assertEquals(replacement, nova.pending().orElseThrow());
    }

    @Test void lostTargetDoesNotCancelIndependentFollow() {
        var ticket = order();
        team.original = false;
        team.attempts.getFirst().reply().complete(PLAN);
        team.requests.tick();
        assertTrue(miner.requestFailure().contains("target"));
        assertEquals(List.of(ticket), team.installs);
    }

    @Test void recheckAfterAnotherRecipientReentersStop() {
        order();
        team.afterInstall = nova::stop;
        team.attempts.getFirst().reply().complete(PLAN);
        team.requests.tick();
        assertEquals(List.of(miner.active().orElseThrow()), team.installs);
        assertTrue(nova.held());
    }

    @Test void expiryBetweenTeammatesDrainsTheDetachedRequestAndAllRemainingTickets() {
        team.lifetimeMs = 60_000;
        order();
        team.now = 59_999;
        team.afterInstall = () -> team.now = 60_000;
        team.attempts.getFirst().reply().complete(PLAN);
        team.requests.tick();
        team.requests.finish(request, PLAN);
        assertEquals(List.of(miner.active().orElseThrow()), team.installs);
        assertTrue(miner.pending().isEmpty());
        assertTrue(nova.pending().isEmpty());
        assertTrue(nova.active().isEmpty());
        assertTrue(nova.requestFailure().contains("timed out"));
        assertEquals(0, team.stats.snapshot().requests().pending());
        assertEquals(1, team.stats.snapshot().requests().attempts());
        assertEquals(1, team.stats.snapshot().orders().timeouts());
    }

    @Test void validateEvenRetiredPlanBeforeInstallingAnyRole() {
        order();
        miner.stop();
        team.attempts.getFirst().reply().complete(PLAN.replace("mine_iron", "bridge_preview"));
        team.requests.tick();
        assertTrue(team.installs.isEmpty());
        assertTrue(nova.pending().isEmpty());
        assertTrue(nova.requestFailure().contains("unauthorized"));
    }

    @Test void mixedOwnersNeverReachProvider() {
        team.owners.put(NOVA, UUID.randomUUID());
        assertThrows(IllegalArgumentException.class, this::order);
        assertTrue(team.attempts.isEmpty());
    }

    @Test void sameOwnerStillNeedsOneRequestId() {
        var tickets = new LinkedHashMap<BotId, Ticket>();
        tickets.put(MINER, miner.begin(request));
        tickets.put(NOVA, nova.begin(UUID.randomUUID()));
        assertThrows(IllegalArgumentException.class, () -> team.requests.start(tickets, ORDER));
        assertTrue(team.attempts.isEmpty());
    }

    @Test void localHoldNeverAcquiresAModelTicket() {
        var input = IntentInput.from(new Envelope("MineBot,Nova", "Nova, follow me. MineBot, stop now."));
        miner.stop();
        var ticket = nova.begin(request);
        team.requests.start(java.util.Map.of(NOVA, ticket), input);
        team.attempts.getFirst().reply().complete("""
                {"plans":{"b1":[{"action":"stop","target":"self","count":0}],
                          "b2":[{"action":"follow","target":"owner","count":0}]}}""");
        team.requests.tick();
        assertEquals(List.of(ticket), team.installs);
        assertTrue(miner.held());
    }
}
