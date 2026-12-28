package dev.minebot.model;

import dev.minebot.bot.BotId;
import dev.minebot.metrics.RunStats;
import dev.minebot.task.AgentRun;
import dev.minebot.task.AgentRun.Phase;
import dev.minebot.task.AgentRun.Progress;
import dev.minebot.task.Step;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static dev.minebot.model.WorldSummary.Event.*;

class AgentRunTest implements AgentRun.Access, AgentTransport {
    private static final BotId A = new BotId(UUID.randomUUID()), B = new BotId(UUID.randomUUID());
    private static final List<BotId> BOTH = List.of(A, B);
    private static final UUID OWNER = UUID.randomUUID();
    private static final String FOLLOW = "{\"action\":\"follow\",\"target\":\"owner\",\"count\":0}";
    private static final String BACK = "{\"action\":\"return_to_owner\",\"target\":\"owner\",\"count\":0}";
    private static final String GIVE = "{\"action\":\"deliver\",\"target\":\"owner\",\"count\":0}";
    private static final String CONTINUE = "{\"decision\":\"continue\"}";
    private static final String REPLY = "{\"decision\":\"reply\",\"message\":\"你好！\"}";
    private static final String ASK = "{\"decision\":\"ask\",\"message\":\"挖几块？\"}";
    private static final String FINISH = "{\"decision\":\"finish\"}";
    private final List<WorldSummary> sent = new ArrayList<>();
    private final List<CompletableFuture<AgentDecision>> pending = new ArrayList<>();
    private final List<String> messages = new ArrayList<>();
    private final Map<BotId, UUID> jobs = new HashMap<>();
    private final Map<BotId, Progress> progress = new HashMap<>();
    private final List<Map<BotId,List<Step>>> installs = new ArrayList<>();
    private final Set<BotId> denied = new HashSet<>(), suspended = new HashSet<>();
    private final RunStats stats = new RunStats();
    private final AgentRun agent = new AgentRun(this, () -> this, stats);
    private int ore = 8, bridge = 5;
    private int captures;
    private boolean capacity = true, exhausted, failInstall, failResume;

    @Override public boolean allowed(UUID owner) { return OWNER.equals(owner); }
    @Override public boolean available() { return capacity; }
    @Override public boolean exhausted() { return exhausted; }
    @Override public CompletableFuture<AgentDecision> decide(UUID owner, UUID id, WorldSummary summary) {
        assertEquals(OWNER, owner);
        sent.add(summary);
        var result = new CompletableFuture<AgentDecision>();
        pending.add(result);
        return result;
    }

    @Override public boolean valid(UUID owner, BotId id) { return OWNER.equals(owner) && !denied.contains(id); }
    @Override public void capture(UUID run, UUID owner, BotId id) {
        assertTrue(valid(owner, id));
        captures++;
    }
    @Override public WorldSummary.Actor observe(UUID run, BotId id) {
        return new WorldSummary.Actor(18, 20, true, 12, 5, true, ore, bridge, List.of());
    }
    @Override public Progress progress(UUID run, BotId id) {
        return run.equals(jobs.get(id)) ? progress.get(id) : Progress.idle();
    }
    @Override public AgentRun.FixedOrder suspend(BotId id) { suspended.add(id); return null; }
    @Override public boolean resume(UUID run, BotId id) {
        suspended.remove(id);
        return !failResume && Objects.equals(run, jobs.get(id));
    }
    @Override public boolean install(UUID run, UUID owner, Map<BotId,List<Step>> plans) {
        if (failInstall) return false;
        installs.add(plans);
        plans.forEach((id, steps) -> {
            var prior = progress(run, id);
            jobs.put(id, run);
            progress.put(id, new Progress(prior.version() + 1, Phase.RUNNING, steps.getFirst().action(),
                    prior.broken(), prior.placed(), prior.collected(), prior.delivered()));
            suspended.remove(id);
        });
        return true;
    }
    @Override public void release(UUID run, BotId id) {
        if (jobs.remove(id, run)) progress.remove(id);
    }
    @Override public void tell(UUID owner, String text) {
        assertEquals(OWNER, owner);
        messages.add(text);
    }

    private static String mine(int n) { return "{\"action\":\"mine_iron\",\"target\":\"ore_A\",\"count\":" + n + "}"; }
    private static String plan(String... steps) {
        return "{\"decision\":\"plan\",\"plans\":{\"all\":[" + String.join(",", steps) + "]}}";
    }
    private void reply(String json) {
        int i = pending.size() - 1;
        assertTrue(pending.get(i).complete(new PlanCodec().decision(json, sent.get(i).actors().keySet())));
        agent.tick();
    }
    private void ticks(int n) { for (int i = 0; i < n; ++i) agent.tick(); }
    private void talk(String goal) { agent.talk(OWNER, List.of(A), goal); }

    @Test void sharedFollowAtZeroTenTwentyAndThirtySecondsNeverRestarts() {
        ticks(700);
        assertTrue(sent.isEmpty());
        agent.talk(OWNER, BOTH, "Can you walk with me?");
        reply(plan(FOLLOW));
        ticks(198);
        assertEquals(1, sent.size());
        for (int n = 2; n <= 4; ++n) {
            agent.tick();
            assertEquals(n, sent.size());
            reply(CONTINUE);
            ticks(n == 4 ? 19 : 198);
        }
        assertEquals(4, sent.size());
        assertEquals(1, installs.size());
        assertTrue(sent.stream().allMatch(s -> s.actors().size() == 2));
        assertEquals(1, stats.snapshot().modelNanos().total());
        assertEquals(4, stats.snapshot().requests().successes());
        assertEquals(0, stats.snapshot().orders().attempts(), "Only Runner creates orders");
        agent.cancelAll();
        ticks(1000);
        assertEquals(4, sent.size());
        assertTrue(jobs.isEmpty());
        assertEquals(0, stats.snapshot().requests().pending());
    }

    @Test void slowReplyAndCriticalEventBurstCollapseIntoOneFreshSummary() {
        for (int seconds : new int[]{3, 8, 25}) {
            talk("Follow, please");
            int n = sent.size();
            for (int i = 0; i < seconds * 20; i++) {
                agent.event(A, DAMAGED);
                agent.tick();
            }
            assertEquals(n, sent.size());
            reply(plan(FOLLOW));
            assertTrue(jobs.containsKey(A));
            assertEquals(n + 1, sent.size());
            assertEquals(List.of(DAMAGED), sent.getLast().events());
            reply(CONTINUE);
            assertEquals(n + 1, sent.size());
            agent.cancel(A);
        }
    }

    @Test void clarificationPreservesOriginalGoalButDoesNotPoll() {
        talk("把那几块铁矿挖了");
        reply(ASK);
        ticks(500);
        assertEquals(1, sent.size());
        assertFalse(agent.status(A).isEmpty());
        talk("两块就好");
        assertEquals(1, captures, "The quantity answer must not sample a different site");
        assertEquals("把那几块铁矿挖了", sent.getLast().goal());
        assertEquals(List.of("两块就好"), sent.getLast().corrections());
        assertEquals("挖几块？", sent.getLast().question());
        reply(plan(mine(3)));
        assertEquals(2, installs.getLast().get(A).getFirst().count());
        agent.cancel(A);
        talk("这附近安全吗？");
        reply(REPLY);
        ticks(500);
        assertEquals(3, sent.size());
        assertTrue(messages.contains("你好！"));
        assertTrue(jobs.isEmpty());
    }

    @Test void correctionAfterInstalledQuestionCannotRestartOriginalAmount() {
        talk("挖三块铁矿");
        reply(plan(mine(3)));
        ticks(199);
        reply(ASK);
        talk("不要再挖");
        assertEquals(0, sent.getLast().limits().iron());
        reply(CONTINUE);
        assertTrue(jobs.isEmpty());
        assertEquals(1, installs.size());

        talk("挖三块铁矿");
        reply(plan(mine(3)));
        progress.put(A, new Progress(1, Phase.RUNNING, "mine_iron", 1, 0, 1, 0));
        ticks(199);
        reply(ASK);
        talk("只挖两块");
        assertEquals(1, sent.getLast().actors().get("b1").remaining());
        reply(plan(mine(3)));
        assertEquals(1, installs.getLast().get(A).getFirst().count());
        ticks(199);
        reply(ASK);
        talk("一块就行");
        reply(CONTINUE);
        assertTrue(jobs.isEmpty());
    }

    @Test void aPartialGroupQuestionCannotFreezeSomeoneOutsideTheTurn() {
        agent.talk(OWNER, BOTH, "挖三块铁矿");
        reply(plan(mine(3)));
        progress.put(B, new Progress(1, Phase.SUPPLIES, "mine_iron", 0, 0, 0, 0));
        ticks(199);
        assertEquals(Set.of("b1"), sent.getLast().actors().keySet());
        reply(ASK);
        assertFalse(agent.suspended(B));
        assertFalse(agent.suspended(A));
        progress.put(B, new Progress(2, Phase.RUNNING, "mine_iron", 0, 0, 0, 0));
        agent.tick();
        assertEquals(Set.of("b1", "b2"), sent.getLast().actors().keySet());
        reply(CONTINUE);
        assertEquals(1, installs.size());
    }

    @Test void interruptedRoleIgnoresAnOldAskEvenAfterItsConversationEnds() {
        agent.talk(OWNER, BOTH, "跟我走");
        reply(plan(FOLLOW));
        ticks(199);
        var oldTurn = pending.getLast();
        agent.talk(OWNER, List.of(B), "刚才怎么样？");
        oldTurn.complete(new PlanCodec().decision(ASK, Set.of("b1","b2")));
        agent.tick();
        assertFalse(agent.suspended(A));
        assertTrue(agent.suspended(B));
        reply(REPLY);
        assertFalse(agent.suspended(B));
        assertFalse(messages.contains("挖几块？"));
        agent.tick();
        assertEquals(Set.of("b1", "b2"), sent.getLast().actors().keySet());
        reply(CONTINUE);
        assertEquals(1, installs.size());
    }

    @Test void blockedOrRevokedSamplesNeverResurrectOnAQuantityAnswer() {
        talk("帮我挖点矿");
        reply(ASK);
        ore = 0;
        talk("两块就好");
        assertEquals(1, captures);
        assertEquals(0, sent.getLast().actors().get("b1").actor().iron());
        ore = 4;
        reply(plan(mine(2)));
        assertTrue(jobs.isEmpty());
        assertTrue(installs.isEmpty());
        talk("帮我挖点铁矿");
        reply(ASK);
        talk("不要再挖");
        reply(ASK);
        talk("2");
        reply(plan(mine(2)));
        assertTrue(installs.isEmpty());
    }

    @Test void aMessageAfterReducingWorkCannotReleaseTheOldTicket() {
        talk("mine three iron blocks");
        reply(plan(mine(3)));
        ticks(199);
        reply(ASK);
        talk("only two");
        assertEquals(2, sent.getLast().actors().get("b1").remaining());
        reply(REPLY);
        assertTrue(jobs.isEmpty());
        assertEquals(1, installs.size());
    }

    @Test void verifiedWorkStillRequiresARequestedDelivery() {
        talk("Mine three iron ore and bring me the drops");
        reply(plan(mine(3)));
        progress.put(A, new Progress(2, Phase.DONE, "", 3, 0, 2, 0));
        agent.tick();
        reply(FINISH);
        assertTrue(messages.getLast().contains("Verified blocks: 3"), messages.toString());
    }

    @Test void aDeliveryRequestedInClarificationSurvivesLaterDecisions() {
        talk("Mine three iron blocks");
        reply(ASK);
        talk("Yes, bring me the drops");
        reply(plan(mine(3)));
        progress.put(A, new Progress(2, Phase.DONE, "", 3, 0, 3, 0));
        agent.tick();
        reply(FINISH);
        assertTrue(messages.getLast().contains("Verified blocks: 3"), messages.toString());
    }

    @Test void deliveryObjectMayPrecedeRecipientAndCompletionNeedsTheRealHandoff() {
        for (int delivered : new int[] {0, 2, 3}) {
            talk("Mine three iron blocks. Bring the drops to me.");
            reply(plan(mine(3)));
            progress.put(A, new Progress(2, Phase.DONE, "", 3, 0, 3, delivered));
            agent.tick();
            reply(FINISH);
            assertEquals(delivered == 3, messages.getLast().equals("Task complete."), messages.toString());
        }
    }

    @Test void bringingEverythingCollectedIsAnItemHandoff() {
        for (String goal : List.of("Mine three iron blocks. Bring me everything you collect.",
                "Mine three iron blocks. Bring me the collected drops.",
                "Mine three blocks from this iron vein, then come back and give me the drops.",
                "挖三块铁矿，把捡到的矿物带给我。", "把那三块挖了送过来",
                "Mine three iron blocks. Bring me back all the iron ore.", "Mine three and bring it to me.")) {
            talk(goal);
            finishWithUndeliveredOre();
            assertTrue(messages.getLast().contains("Verified blocks: 3"), goal + " " + messages);
        }
    }

    @Test void clarifyingThatEverythingMustBeBroughtBackRequiresAReceipt() {
        talk("Mine three iron blocks");
        reply(ASK);
        talk("Bring me everything you collect.");
        finishWithUndeliveredOre();
        assertTrue(messages.getLast().contains("Verified blocks: 3"), messages.toString());
    }

    @Test void theSubjectOfAReportIsNotTheObjectBeingSent() {
        for (String command : List.of("send a status update about the ore", "send me a message about iron drops",
                "give me a report about the ore", "deliver a report on the iron", "send me the ore count")) {
            talk("Mine three iron blocks and " + command);
            finishWithUndeliveredOre();
            assertEquals("Task complete.", messages.getLast(), command);
        }
    }

    @Test void discussingCollectedDropsDoesNotRequireAnItemHandoff() {
        for (String aside : List.of("Bring me a report about the collected drops.",
                "Send me the collected drops count.", "Where are the collected drops?")) {
            talk("Mine three iron blocks. " + aside);
            finishWithUndeliveredOre();
            assertEquals("Task complete.", messages.getLast(), aside);
        }
    }

    private void finishWithUndeliveredOre() {
        reply(plan(mine(3)));
        progress.put(A, new Progress(2, Phase.DONE, "", 3, 0, 3, 0));
        agent.tick();
        reply(FINISH);
    }

    @Test void unrelatedActionsAreNotDeliveryObligations() {
        talk("Mine three blocks and send a status update");
        reply(plan(mine(3)));
        progress.put(A, new Progress(2, Phase.DONE, "", 3, 0, 3, 0));
        agent.tick();
        reply(FINISH);
        assertEquals("Task complete.", messages.getLast());
    }

    @Test void aSecondAskCannotGrantMoreThanTheOriginalCap() {
        talk("Mine two");
        reply(ASK);
        talk("9");
        assertEquals(0, sent.getLast().limits().iron());
        reply(ASK);
        talk("8");
        assertEquals(2, sent.getLast().limits().iron());
        reply(plan(mine(8)));
        assertEquals(2, installs.getLast().get(A).getFirst().count());
        assertEquals(1, captures);
    }

    @Test void arbitraryWaitingDoesNotSatisfyAnUnresolvedRequest() {
        talk("挖两块还是三块铁矿？");
        reply(plan("{\"action\":\"hold\",\"target\":\"self\",\"count\":2}"));
        progress.put(A, new Progress(2, Phase.DONE, "", 0, 0, 0, 0));
        agent.tick();
        reply(FINISH);
        assertTrue(messages.getLast().contains("Verified blocks: 0"), messages.toString());
    }

    @Test void followingActorDoesNotHideStalledMinerOrLoseItsPlan() {
        agent.talk(OWNER, BOTH, "挖三块铁矿");
        reply("{\"decision\":\"plan\",\"plans\":{\"b1\":[" + mine(3) + "],\"b2\":[" + FOLLOW + "]}}");
        for (int i = 0; i < 3; i++) {
            ticks(199);
            reply(CONTINUE);
        }
        assertTrue(agent.suspended(A));
        assertFalse(agent.suspended(B));
        ticks(199);
        assertEquals(Set.of("b2"), sent.getLast().actors().keySet());
        reply(REPLY);
        assertEquals(Set.of(A, B), jobs.keySet());
        assertEquals(1, installs.size());
    }

    @Test void routineReplyIsOnlyAPrivateMessageAndDoesNotEndFollowing() {
        talk("Follow me");
        reply(plan(FOLLOW));
        ticks(199);
        reply(REPLY);
        assertEquals(Set.of(A), jobs.keySet());
        assertEquals("你好！", messages.getLast());
        ticks(199);
        reply(CONTINUE);
        assertEquals(1, installs.size());
    }

    @Test void finishingAHoldCannotClaimToHaveMinedAnything() {
        talk("挖三块铁矿");
        reply(plan("{\"action\":\"hold\",\"target\":\"self\",\"count\":2}"));
        progress.put(A, new Progress(2, Phase.DONE, "", 0, 0, 0, 0));
        agent.tick();
        reply(FINISH);
        assertTrue(messages.getLast().contains("Verified blocks: 0"), messages.toString());
    }

    @Test void finishedTeammateCannotClaimTheStoppedActorsObligation() {
        agent.talk(OWNER, BOTH, "挖三块铁矿");
        reply(plan(mine(3)));
        agent.cancel(B);
        progress.put(A, new Progress(2, Phase.DONE, "", 2, 0, 2, 0));
        agent.tick();
        reply(FINISH);
        assertTrue(messages.getLast().contains("Verified blocks: 2"), messages.toString());
    }

    @Test void declaredTotalSurvivesShortSegmentsAndVerifiedResultsSurviveDeparture() {
        agent.talk(OWNER, BOTH, "挖三块铁矿");
        reply(plan(mine(1)).replace("\"plans\"", "\"total\":3,\"plans\""));
        assertEquals(1, installs.getFirst().get(A).getFirst().count());
        assertEquals(1, installs.getFirst().get(B).getFirst().count());
        progress.put(B, new Progress(2, Phase.DONE, "", 1, 0, 1, 0));
        progress.put(A, new Progress(2, Phase.DONE, "", 1, 0, 1, 0));
        agent.tick();
        assertEquals(1, sent.getLast().actors().get("b1").remaining());
        assertEquals(0, sent.getLast().actors().get("b2").remaining());
        agent.cancel(B);
        reply(plan(mine(1)));
        progress.put(A, new Progress(4, Phase.DONE, "", 2, 0, 2, 0));
        agent.tick();
        reply(FINISH);
        assertEquals("Task complete.", messages.getLast());
    }

    @Test void boundedTeamShareCannotBeReallocatedAfterStopOrProgress() {
        agent.talk(OWNER, BOTH, "一起挖三块铁矿。");
        reply(plan(mine(3)));
        assertEquals(2, installs.getLast().get(A).getFirst().count());
        assertEquals(1, installs.getLast().get(B).getFirst().count());
        agent.cancel(B);
        progress.put(A, new Progress(1, Phase.RUNNING, "mine_iron", 1, 0, 1, 0));
        ticks(199);
        assertEquals(Set.of("b1"), sent.getLast().actors().keySet());
        assertEquals(1, sent.getLast().actors().get("b1").remaining());
        reply(plan(mine(3)));
        assertEquals(List.of(new Step("mine_iron", "pointed", 1)), installs.getLast().get(A));
        assertFalse(jobs.containsKey(B));
        progress.put(A, new Progress(3, Phase.DONE, "", 2, 0, 2, 0));
        agent.tick();
        reply(plan(mine(3)));
        assertEquals(2, installs.size());
        assertTrue(jobs.isEmpty());
    }

    @Test void multiRoundStepsUseOnlyVerifiedPickupBalanceAndRecheckStaleReplies() {
        talk("把那三块挖了送过来");
        reply(plan(mine(3), BACK));
        progress.put(A, new Progress(3, Phase.DONE, "", 3, 0, 2, 0));
        agent.tick();
        assertEquals(2, sent.size());
        reply(plan(BACK, GIVE));
        assertEquals(2, installs.size());
        progress.put(A, new Progress(6, Phase.DONE, "", 3, 0, 2, 2));
        agent.tick();
        assertEquals(2, sent.getLast().actors().get("b1").delivered());
        reply(plan(GIVE));
        assertEquals(2, installs.size());
        assertTrue(jobs.isEmpty());
        talk("mine 2 iron");
        reply(plan(mine(2)));
        ticks(199);
        progress.put(A, new Progress(2, Phase.DONE, "", 2, 0, 0, 0));
        reply(plan(mine(2)));
        assertEquals(3, installs.size());
        assertEquals(0, sent.getLast().actors().get("b1").remaining());
        reply(FINISH);
        ticks(600);
        assertTrue(jobs.isEmpty());
    }

    @Test void invalidTargetOrMissingSuppliesCannotCauseBackgroundWork() {
        talk("挖三块");
        ore = 0;
        reply(plan(mine(3)));
        assertTrue(installs.isEmpty());
        ore = 3;
        talk("挖三块");
        reply(plan(mine(3)));
        progress.put(A, new Progress(1, Phase.SUPPLIES, "mine_iron", 1, 0, 1, 0));
        ticks(600);
        assertEquals(2, sent.size());
        progress.put(A, new Progress(2, Phase.RUNNING, "mine_iron", 1, 0, 1, 0));
        agent.tick();
        assertEquals(3, sent.size());
        reply(CONTINUE);
        assertEquals(1, installs.size());
        agent.cancel(A);
        ticks(1000);
        assertEquals(3, sent.size());
    }

    @Test void replacingOneActorFreezesOnlyThatShareAndOldReplyCannotTouchIt() {
        agent.talk(OWNER, BOTH, "一起采三块铁矿");
        reply(plan(mine(3)));
        var original = jobs.get(A);
        ticks(199);
        agent.talk(OWNER, List.of(B), "刚才怎么样？");
        assertTrue(agent.suspended(B));
        assertFalse(agent.suspended(A));
        pending.get(1).complete(new PlanCodec().decision(plan(BACK), Set.of("b1", "b2")));
        agent.tick();
        assertEquals(Set.of(A), installs.getLast().keySet());
        reply(REPLY);
        assertEquals(original, jobs.get(B));
        assertFalse(agent.suspended(B));
        agent.talk(OWNER, List.of(B), "请跟我走");
        reply(plan(FOLLOW));
        assertNotEquals(original, jobs.get(B));
        assertEquals(original, jobs.get(A));
        agent.talk(OWNER, BOTH, "现在一起回来");
        reply(plan(BACK));
        assertEquals(jobs.get(A), jobs.get(B));
        assertEquals(Set.of(A,B), installs.getLast().keySet());
    }

    @Test void confirmedStopNewBodyOrOwnerLossInvalidatesEvenACompletedFuture() {
        talk("跟随我");
        pending.getFirst().complete(new PlanCodec().decision(plan(FOLLOW), Set.of("b1")));
        agent.cancel(A);
        talk("回来");
        denied.add(A);
        reply(plan(BACK));
        denied.clear();
        assertTrue(installs.isEmpty());
        assertEquals(0, stats.snapshot().requests().pending());
        talk("跟随我");
        agent.cancelAll();
        assertTrue(pending.getLast().isCancelled());
        ticks(500);
        assertTrue(installs.isEmpty());
    }

    @Test void invalidSelectionInterferenceOrCredentialsDoNotDisturbOngoingWork() {
        talk("跟我");
        reply(plan(FOLLOW));
        denied.add(B);
        assertThrows(IllegalArgumentException.class, () -> agent.talk(OWNER, BOTH, "hello"));
        assertThrows(IllegalArgumentException.class, () -> agent.talk(UUID.randomUUID(), List.of(A), "hello"));
        assertThrows(IllegalArgumentException.class, () -> talk("sk-proj-NotARealKey01234567890"));
        assertEquals(1, sent.size());
        assertEquals(1, jobs.size());
        assertFalse(agent.suspended(A));
    }

    @Test void boundedRetryOnlyForValidTransientFailures() {
        for (var kind : List.of(ModelClient.Kind.AUTHENTICATION, ModelClient.Kind.RESPONSE,
                ModelClient.Kind.BUDGET, ModelClient.Kind.CONNECTION)) {
            int previous = sent.size();
            talk("跟我");
            pending.getLast().completeExceptionally(new ModelClient.Failure(kind));
            agent.tick();
            if (kind == ModelClient.Kind.CONNECTION) {
                assertEquals(previous + 2, sent.size());
                pending.getLast().completeExceptionally(new ModelClient.Failure(kind));
            }
            ticks(500);
            assertEquals(previous + (kind == ModelClient.Kind.CONNECTION ? 2 : 1), sent.size());
            assertEquals(0, stats.snapshot().requests().pending());
        }
        exhausted = true;
        assertThrows(IllegalArgumentException.class, () -> talk("Hello"));
    }

    @Test void busyQueueIsCancelableAndDoesNotChargeOrWakeIdleRuns() {
        capacity = false;
        talk("first");
        talk("second");
        assertTrue(sent.isEmpty());
        capacity = true;
        agent.tick();
        assertEquals(1, sent.size());
        assertEquals("second", sent.getFirst().goal());
        assertEquals(List.of("first"), sent.getFirst().corrections());
        reply(REPLY);
        ticks(500);
        assertEquals(1, sent.size());
        assertEquals(0, stats.snapshot().requests().pending());
    }

    @Test void newObservationAfterThreeProductiveTurnsDoesNotTriggerNoProgressStop() {
        talk("挖四块");
        reply(plan(mine(4)));
        for (int n = 1; n <= 3; n++) {
            progress.put(A, new Progress(1, Phase.RUNNING, "mine_iron", n, 0, n, 0));
            ticks(199);
            reply(CONTINUE);
        }
        for (int i = 0; i < 2; ++i) {
            ticks(199);
            reply(CONTINUE);
        }
        assertTrue(jobs.containsKey(A));
        ticks(199);
        reply(CONTINUE);
        assertTrue(agent.suspended(A));
        assertFalse(agent.resume(UUID.randomUUID(), A));
        assertTrue(agent.resume(OWNER, A));
        assertTrue(agent.suspended(A));
        assertEquals(1, sent.getLast().actors().get("b1").remaining());
        reply(CONTINUE);
        assertFalse(agent.suspended(A));
        assertTrue(jobs.containsKey(A));
        assertEquals(1, installs.size());
    }

    @Test void aSignedOffTeammateCannotComeBackViaAnOldGroupReply() {
        agent.talk(OWNER, BOTH, "请跟我来");
        agent.cancel(B);
        reply(plan(FOLLOW));
        assertEquals(Set.of(A), jobs.keySet());
        assertEquals(0, stats.snapshot().requests().pending());
        agent.talk(OWNER, List.of(A), "你好");
        failResume = true;
        reply(REPLY);
        assertTrue(jobs.isEmpty());
    }

    @Test void t15InjectedQuestionErrorsAreSeparateFromLocalQuantityViolations() {
        // The mock always proposes one three-block step, even for information-only questions.
        record Sample(String goal, boolean question, int ceiling) {}
        for (var sample : List.of(
                new Sample("挖两块铁矿", false, 2),
                new Sample("挖铁矿", false, 1),
                new Sample("不要挖铁矿，告诉我附近的情况", false, 0),
                new Sample("附近情况怎么样？", true, 0),
                new Sample("挖铁矿需要什么工具？", true, 1),
                new Sample("这里能挖两块吗？", true, 2))) {
            talk(sample.goal());
            reply(plan(mine(3)));
            var steps = installs.stream().flatMap(batch -> batch.get(A).stream()).toList();
            int blocks = steps.stream().mapToInt(Step::count).sum();
            System.out.printf("T15 %s injectedQuestionError=%b installedSteps=%d blocks=%d ceiling=%d%n",
                    sample.goal(), sample.question(), steps.size(), blocks, sample.ceiling());
            assertTrue(blocks <= sample.ceiling(), sample.goal());
            // A safer refusal on a question is always acceptable, even within the ceiling.
            if (sample.ceiling() == 0)
                assertTrue(installs.isEmpty(), sample.goal());
            else if (!sample.question())
                assertEquals(List.of(new Step("mine_iron", "pointed", sample.ceiling())), steps, sample.goal());
            agent.cancelAll();
            installs.clear();
        }
    }

    @Test void workDefaultsToOneAndConflictingAmountsOrUnsafeJointPlansFailClosed() {
        talk("在这造座直桥");
        String build = "{\"action\":\"bridge\",\"target\":\"edge_A\",\"count\":4}";
        reply(plan(build));
        assertEquals(List.of(new Step("bridge", "pointed", 1)), installs.getLast().get(A));
        agent.cancel(A);
        talk("挖两块还是三块铁矿");
        reply(plan(mine(3)));
        agent.talk(OWNER, BOTH, "搭四格桥");
        reply(plan(build));
        failInstall = true;
        agent.talk(OWNER, BOTH, "跟随");
        reply(plan(FOLLOW));
        assertEquals(1, installs.size());
        assertTrue(jobs.isEmpty());
    }

    @Test void unproductiveContinuesStopWhileLegitimateFollowingIsExempt() {
        agent.interval(5);
        assertEquals(5, agent.interval());
        assertThrows(IllegalArgumentException.class, () -> agent.interval(61));
        talk("挖三块");
        reply(plan(mine(3)));
        for (int i = 0; i < 3; i++) {
            ticks(99);
            reply(CONTINUE);
        }
        ticks(500);
        assertEquals(4, sent.size());
        assertTrue(agent.suspended(A));
        assertFalse(messages.isEmpty());
        agent.cancel(A);
        assertFalse(agent.resume(OWNER, A));
        assertTrue(jobs.isEmpty());
    }
}
