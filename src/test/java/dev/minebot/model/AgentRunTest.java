package dev.minebot.model;

import dev.minebot.bot.BotId;
import dev.minebot.bot.ContextStore;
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
    private int providerReads;
    private boolean offline;
    private boolean survival = true;
    @Override public boolean canFollow(UUID owner) { return survival; }
    private AgentRun.FixedOrder fixed;
    private final AgentRun agent = new AgentRun(this, () -> { providerReads++; return this; }, stats);
    private int ore = 8, bridge = 5;
    private int captures;
    private boolean capacity = true, exhausted, failInstall, failResume;

    @Override public boolean allowed(UUID owner) { return !offline && OWNER.equals(owner); }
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
    @Override public boolean hasOrder(BotId id) { return id.equals(A) && fixed != null; }
    @Override public AgentRun.FixedOrder suspend(BotId id) {
        suspended.add(id);
        return hasOrder(id) ? fixed : null;
    }
    private void fixedOrder(String action) {
        fixed = new AgentRun.FixedOrder() {
            @Override public Progress progress() { return new Progress(1, Phase.RUNNING, action, 0, 0, 0, 0); }
            @Override public boolean safeToResume() { return fixed == this && !failResume; }
            @Override public void cancel() { if (fixed == this) fixed = null; }
        };
    }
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

    @Test void qualifiedStopsNeverConsultTheProviderEvenWithPendingOrFixedOrders() {
        for (String phrase : List.of("停止跟随我", "停止挖矿", "别再挖铁了", "请暂停挖铁矿！", "停止搭桥")) {
            for (int state = 0; state < 3; state++) {
                fixedOrder(phrase.contains("跟") ? "follow" : phrase.contains("桥") ? "bridge" : "mine_iron");
                if (state == 1) talk("你在干什么");
                if (state == 2) {
                    talk("跟着我");
                    reply(plan(FOLLOW));
                }
                exhausted = state == 1;
                offline = state == 2;
                int reads = providerReads, calls = sent.size();
                String receipt = agent.talk(OWNER, List.of(A), phrase);
                assertEquals(reads, providerReads, phrase);
                assertTrue(receipt.contains("已停止"));
                if (state == 1) assertTrue(pending.getLast().isCancelled());
                ticks(250);
                assertEquals(calls, sent.size());
                assertNull(fixed);
                assertTrue(jobs.isEmpty());
                assertFalse(agent.assigned(A));
                exhausted = offline = false;
            }
        }
    }

    @Test void ambiguitySurvivesQuestionsOverFixedOrders() { checkAmbiguousHold(true); }
    @Test void ambiguitySurvivesQuestionsOverAgentOrders() { checkAmbiguousHold(false); }

    @Test void aSharedQuestionOnlyReleasesTeammatesWithoutAnUnresolvedHold() {
        agent.talk(OWNER, BOTH, "跟随我");
        reply(plan(FOLLOW));
        UUID original = jobs.get(A);
        talk("换一个");
        agent.talk(OWNER, BOTH, "你们在做什么？");
        reply(REPLY);
        assertTrue(agent.suspended(A));
        assertFalse(agent.suspended(B));
        assertEquals(original, jobs.get(B));
        talk("返回");
        reply(plan(BACK));
        assertFalse(agent.suspended(A));
        assertNotEquals(original, jobs.get(A));
        assertEquals(original, jobs.get(B));
    }

    private void checkAmbiguousHold(boolean direct) {
        if (direct) fixedOrder("follow");
        else {
            talk("跟随我");
            reply(plan(FOLLOW));
        }
        var ticket = jobs.get(A);
        talk("换一个");
        for (String question : List.of("你在干什么", "刚才怎么样？")) {
            talk(question);
            reply(REPLY);
            assertTrue(agent.suspended(A));
            assertTrue(agent.status(A).contains("clarification"));
        }
        talk("继续");
        reply(CONTINUE);
        assertFalse(agent.suspended(A));
        if (direct) assertNotNull(fixed);
        else assertEquals(ticket, jobs.get(A));
        talk("换一个");
        talk("你在干什么");
        talk("停止跟随我");
        assertTrue(pending.getLast().isCancelled());
        talk("继续");
        reply(CONTINUE);
        assertNull(fixed);
        assertTrue(jobs.isEmpty());
        assertFalse(agent.assigned(A));
    }

    @Test void localStopBeatsBudgetAndCancelsOnlyTheNamedCompanion() {
        for (String stop : List.of("停", "等一下！", "暂停", "打住", "停止", "别跟了", "STOP.")) {
            agent.talk(OWNER, BOTH, "跟随我");
            reply(plan(FOLLOW));
            int before = sent.size();
            exhausted = true;
            assertThrows(IllegalArgumentException.class, () -> agent.talk(UUID.randomUUID(), List.of(A), stop));
            assertEquals(Set.of(A, B), jobs.keySet());
            talk(stop);
            agent.tick();
            assertEquals(before, sent.size());
            assertEquals(Set.of(B), jobs.keySet());
            exhausted = false;
            agent.cancelAll();
        }
    }

    @Test void localStopDiscardsPendingPlansAndClarificationsEvenWithoutAConnection() {
        var offline = new AgentRun(this, () -> { throw new AssertionError("requested transport"); }, stats);
        talk("跟随");
        var old = pending.getLast();
        talk("停下");
        assertTrue(old.isCancelled());
        talk("挖铁矿");
        reply(ASK);
        talk("暂停");
        assertFalse(agent.assigned(A));
        assertEquals(2, sent.size());
        offline.talk(OWNER, List.of(A), "停");
    }

    @Test void replacementCannotResumeOldFollowOrAnswerAStaleQuestion() {
        talk("跟随我");
        reply(plan(FOLLOW));
        talk("换成返回");
        reply(REPLY);
        assertTrue(jobs.isEmpty());
        talk("挖铁矿");
        reply(ASK);
        talk("改成跟随");
        assertEquals("改成跟随", sent.getLast().goal());
        assertEquals("", sent.getLast().question());
        assertEquals(0, sent.getLast().limits().iron());
        reply(plan(FOLLOW));
        exhausted = true;
        assertThrows(IllegalArgumentException.class, () -> talk("换成返回"));
        assertTrue(jobs.isEmpty());
    }

    @Test void questionsSeeLiveActionAndCannotReplaceItWithAnotherPlan() {
        talk("跟着我");
        reply(plan(FOLLOW));
        var ticket = jobs.get(A);
        for (String question : List.of("不要停", "如果我说停会怎样", "你在干什么？")) {
            talk(question);
            assertEquals("follow", sent.getLast().actors().get("b1").action());
            assertEquals("running", sent.getLast().actors().get("b1").phase());
            reply(REPLY);
            assertEquals(ticket, jobs.get(A));
        }
        talk("你在做什么");
        reply(plan(BACK));
        assertEquals(1, installs.size());
    }

    @Test void ambiguousInterjectionFreezesAndAsksBeforeAnyNewAction() {
        talk("跟我");
        reply(plan(FOLLOW));
        agent.talk(OWNER, List.of(A), "换一个吧");
        assertTrue(agent.suspended(A));
        assertTrue(agent.status(A).contains("clarification"));
        assertEquals(1, sent.size());
        talk("返回");
        reply(REPLY);
        assertTrue(jobs.isEmpty());
    }

    private String endpoint = "c".repeat(64);
    @Override public String contextKey() { return endpoint; }

    private void switchTo(String next) {
        String previous = endpoint;
        var old = new AgentTransport() {
            @Override public String contextKey() { return previous; }
            @Override public boolean allowed(UUID id) { return false; }
            @Override public boolean available() { return false; }
            @Override public boolean exhausted() { return true; }
            @Override public CompletableFuture<AgentDecision> decide(UUID id, UUID request, WorldSummary summary) {
                throw new AssertionError();
            }
        };
        endpoint = next;
        agent.providerChanged(old, this);
    }

    @Test void switchingModelsCancelsOldOrdersButKeepsTheSharedEndpoint() {
        talk("海边的灯塔叫什么？");
        reply(REPLY);
        talk("跟着我");
        var stale = pending.getLast();
        switchTo(endpoint);
        assertTrue(stale.isCancelled());
        assertTrue(installs.isEmpty());
        talk("刚才聊了什么？");
        assertTrue(sent.getLast().json().contains("灯塔"));
        reply(REPLY);
        switchTo("d".repeat(64));
        talk("刚才聊了什么？");
        assertFalse(sent.getLast().json().contains("灯塔"));
        reply(REPLY);
        assertThrows(IllegalArgumentException.class, () -> agent.context(OWNER, List.of(A), "transfer", ""));
        assertEquals(4, sent.size());
    }

    @Test void providerTransferRequiresExactTeamAndCurrentConnectionAndCopiesNotesOnly() {
        talk("记住我偏爱雪山");
        reply(REPLY.replace("你好！", "春天的花开了"));
        agent.talk(OWNER, BOTH, "记住我偏爱白桦林");
        reply(REPLY);
        switchTo("a".repeat(64));
        assertThrows(IllegalArgumentException.class, () -> agent.context(OWNER, BOTH, "confirm", ""));
        assertFalse(agent.context(OWNER, BOTH, "show", "").toString().contains("白桦"));
        var preview = agent.context(OWNER, BOTH, "transfer", "");
        assertTrue(preview.toString().contains("30"));
        assertThrows(IllegalArgumentException.class, () -> agent.context(OWNER, List.of(A), "confirm", ""));
        agent.context(OWNER, BOTH, "transfer", "");
        agent.context(OWNER, List.of(B, A), "confirm", "");
        assertTrue(agent.context(OWNER, BOTH, "show", "").toString().contains("白桦"));
        assertThrows(IllegalArgumentException.class, () -> agent.context(OWNER, BOTH, "confirm", ""));
        agent.context(OWNER, List.of(A), "transfer", "");
        agent.context(OWNER, List.of(A), "confirm", "");
        assertEquals(2, sent.size());
        talk("还记得吗？");
        assertTrue(sent.getLast().notes().contains("preference: 我偏爱雪山"));
        assertTrue(sent.getLast().history().isEmpty());
        assertFalse(sent.getLast().json().contains("春天"));
        assertEquals(WorkLimits.NONE, sent.getLast().limits());
        reply(REPLY);
        switchTo("b".repeat(64));
        agent.context(OWNER, List.of(A), "transfer", "");
        switchTo(endpoint);
        assertThrows(IllegalArgumentException.class, () -> agent.context(OWNER, List.of(A), "confirm", ""));
        switchTo("a".repeat(64));
        switchTo("b".repeat(64));
        agent.context(OWNER, List.of(A), "transfer", "");
        agent.context(OWNER, List.of(A), "clear", "");
        assertThrows(IllegalArgumentException.class, () -> agent.context(OWNER, List.of(A), "confirm", ""));
        switchTo("a".repeat(64));
        assertFalse(agent.context(OWNER, List.of(A), "show", "").toString().contains("雪山"));
        assertTrue(agent.context(OWNER, BOTH, "show", "").toString().contains("白桦"));
    }

    @Test void contextControlsAreLocalAndDoNotReviveAPendingReply() {
        talk("请记住我喜欢桦木");
        reply(REPLY);
        agent.talk(OWNER, BOTH, "记住团队喜欢石头");
        reply(REPLY);
        agent.talk(OWNER, BOTH, "上一条是什么？");
        var stale = pending.getLast();
        assertTrue(stale.complete(new PlanCodec().decision(REPLY, Set.of("b1", "b2"))));
        var calls = sent.size();
        exhausted = true;
        assertThrows(IllegalArgumentException.class, () -> agent.context(UUID.randomUUID(), BOTH, "show", ""));
        denied.add(A);
        assertThrows(IllegalArgumentException.class, () -> agent.context(OWNER, BOTH, "clear", ""));
        denied.clear();
        assertTrue(agent.context(OWNER, List.of(B, A), "show", "").toString().contains("石头"));
        agent.context(OWNER, BOTH, "clear", "");
        agent.tick();
        assertFalse(agent.context(OWNER, BOTH, "show", "").toString().contains("石头"));
        assertTrue(agent.context(OWNER, List.of(A), "show", "").toString().contains("桦木"));
        assertTrue(agent.context(OWNER, BOTH, "limit", "8192").toString().contains("8192"));
        assertTrue(agent.context(OWNER, BOTH, "status", "").toString().contains("8192"));
        agent.context(OWNER, BOTH, "compact", "");
        assertEquals(calls, sent.size());
        exhausted = false;
        agent.talk(OWNER, BOTH, "记得什么？");
        assertEquals(8192, sent.getLast().contextLimit());
        assertTrue(sent.getLast().notes().isEmpty() && sent.getLast().history().isEmpty());
        assertTrue(installs.isEmpty());
    }

    @Test void clearDuringAskCannotInterpolateAStaleGoalOrRevokeAForeignTeam() {
        talk("挖四块铁矿");
        reply(ASK);
        agent.context(OWNER, List.of(A), "clear", "");
        talk("两块");
        assertEquals("两块", sent.getLast().goal());
        assertTrue(sent.getLast().question().isEmpty());
        assertEquals(WorkLimits.NONE, sent.getLast().limits());
        reply(plan(mine(2)));
        assertTrue(installs.isEmpty());
        agent.talk(OWNER, BOTH, "跟着我");
        var before = pending.getLast();
        agent.context(OWNER, List.of(A), "clear", "");
        assertFalse(before.isCancelled());
        reply(plan(FOLLOW));
        assertEquals(2, installs.getLast().size());
    }

    @Test void forgettingAnInstalledJobCannotWriteBackItsLastReceipt() {
        talk("挖五块铁矿");
        reply(plan(mine(5)));
        progress.put(A, new Progress(2, Phase.RUNNING, "mine_iron", 3, 0, 2, 0));
        agent.tick();
        assertTrue(agent.context(OWNER, List.of(A), "show", "").toString().contains("broken=3"));
        agent.forget(A);
        assertTrue(jobs.isEmpty());
        var display = agent.context(OWNER, List.of(A), "show", "").toString();
        talk("刚才的进度如何？");
        var request = sent.getLast();
        assertAll(() -> assertFalse(display.contains("task:") || display.contains("verified:")),
                () -> assertTrue(request.notes().isEmpty()), () -> assertTrue(request.history().isEmpty()));
    }

    @Test void cancelAllErasesDurableNotesEvenAfterDeparture() {
        agent.context(OWNER, List.of(A), "limit", "8192");
        talk("记住我喜欢桦木");
        reply(REPLY);
        agent.depart(A);
        agent.cancelAll();
        talk("我的偏好是什么？");
        assertTrue(sent.getLast().notes().isEmpty());
        assertEquals(65536, sent.getLast().contextLimit());
    }

    @Test void forgetOnReopenErasesEveryMatchingRosterButKeepsUnrelatedNotes(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path root) {
        try (var store = ContextStore.open(root, true)) {
            var first = new AgentRun(this, () -> this, stats, store);
            first.context(OWNER, BOTH, "limit", "8192");
            first.talk(OWNER, BOTH, "记住我喜欢桦木");
            answer(first, REPLY);
            first.talk(OWNER, List.of(A), "记住我喜欢石砖");
            answer(first, REPLY);
            first.talk(OWNER, List.of(B), "记住我喜欢云杉");
            answer(first, REPLY);
            first.endSession();
        }
        try (var store = ContextStore.open(root, true)) {
            assertTrue(store.healthy());
            new AgentRun(this, () -> this, stats, store).forget(A);
        }
        try (var store = ContextStore.open(root, true)) {
            assertTrue(store.healthy());
            var last = new AgentRun(this, () -> this, stats, store);
            assertTrue(last.context(OWNER, List.of(B), "show", "").toString().contains("云杉"));
            assertFalse(last.context(OWNER, List.of(A), "show", "").toString().contains("石砖"));
            last.talk(OWNER, BOTH, "我的偏好是什么？");
            assertTrue(sent.getLast().notes().isEmpty());
            assertEquals(65536, sent.getLast().contextLimit());
        }
    }

    @Test void clearingAPrivateQuestionResumesTheSameTeamTicketOnlyIfSafe() {
        agent.talk(OWNER, BOTH, "跟随我");
        reply(plan(FOLLOW));
        var ticket = jobs.get(A);
        talk("你在做什么？");
        assertTrue(agent.suspended(A));
        agent.context(OWNER, List.of(A), "clear", "");
        assertTrue(pending.getLast().isCancelled());
        assertEquals(Map.of(A, ticket, B, ticket), jobs);
        assertTrue(agent.assigned(A));
        assertFalse(agent.suspended(A) || suspended.contains(A));
        talk("你在做什么？");
        failResume = true;
        agent.context(OWNER, List.of(A), "clear", "");
        assertEquals(Map.of(B, ticket), jobs);
        assertFalse(agent.assigned(A));
        assertEquals(1, installs.size());
    }

    @Test void clearingAQuestionPreservesAnUnrelatedSafeFixedOrder() {
        fixedOrder("follow");
        var ticket = fixed;
        talk("你在做什么？");
        agent.context(OWNER, List.of(A), "clear", "");
        assertSame(ticket, fixed);
        assertFalse(agent.assigned(A));
        talk("你在做什么？");
        failResume = true;
        agent.context(OWNER, List.of(A), "clear", "");
        assertNull(fixed);
    }

    @Test void clearingASuspendedTeamDoesNotLeaveAStaleTicketUnderAPrivateQuestion() {
        agent.talk(OWNER, BOTH, "跟随我");
        reply(plan(FOLLOW));
        talk("你在做什么？");
        agent.context(OWNER, BOTH, "clear", "");
        assertTrue(jobs.isEmpty());
        assertTrue(agent.assigned(A));
        reply(REPLY);
        assertEquals(List.of("你好！"), messages, "A cleared ticket must not be resumed or produce a safety warning");
        assertFalse(agent.assigned(A));
    }

    @Test void bothSidesOfConversationAreFilteredBeforeDisplayReplayAndCompaction() {
        talk("我的微信是 maple_123");
        reply(REPLY);
        talk("你知道联系方式吗？");
        reply(REPLY.replace("你好！", "我的微信是 birch_456"));
        var display = agent.context(OWNER, List.of(A), "show", "").toString();
        talk("树林在哪里？");
        var recent = sent.getLast().json();
        reply(REPLY);
        agent.context(OWNER, List.of(A), "compact", "");
        var compacted = agent.context(OWNER, List.of(A), "show", "").toString();
        talk("还有什么？");
        var request = sent.getLast();
        assertTrue(request.json().contains("树林在哪里"));
        for (String value : List.of(display, recent, compacted, request.json(), request.notes().toString()))
            assertFalse(value.contains("maple_123") || value.contains("birch_456"), value);
    }

    @Test void sensitiveClarifyingQuestionsDoNotLeakThroughLastQuestion() {
        talk("挖铁矿");
        reply(ASK.replace("挖几块？", "微信是 maple_123 吗？"));
        talk("两块");
        assertEquals(2, sent.getLast().limits().iron());
        assertFalse(sent.getLast().json().contains("maple_123"));
    }

    @Test void priorSensitiveGoalDoesNotReturnAsBackgroundForAClarification() {
        talk("挖铁矿，我的微信是 maple_123");
        reply(ASK);
        talk("两块");
        var request = sent.getLast();
        assertEquals(2, request.limits().iron());
        assertEquals(List.of("两块"), request.corrections());
        assertFalse(request.json().contains("maple_123"));
    }

    @Test void worldRestartKeepsOnlySanitizedNotesAndVerifiedWork(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)
            throws Exception {
        try (var store = dev.minebot.bot.ContextStore.open(root, true)) {
            var one = new AgentRun(this, () -> this, stats, store);
            one.context(OWNER, List.of(A), "limit", "32768");
            one.talk(OWNER, List.of(A), "记住我喜欢桦木");
            answer(one, REPLY.replace("你好！", "模型原话紫色"));
            one.talk(OWNER, List.of(A), "海上的孤岛还有多远？");
            answer(one, REPLY);
            one.talk(OWNER, List.of(A), "挖五块铁矿");
            answer(one, plan(mine(5)));
            progress.put(A, new Progress(2, Phase.RUNNING, "mine_iron", 3, 0, 2, 0));
            one.tick();
            one.endSession();
        }
        var file = java.nio.file.Files.readString(root.resolve("minebot-context-local.json"));
        assertFalse(file.contains("紫色") || file.contains("孤岛") || file.contains("挖五块"));
        assertTrue(file.contains("桦木"));
        int prior = installs.size();
        try (var store = dev.minebot.bot.ContextStore.open(root, true)) {
            var two = new AgentRun(this, () -> this, stats, store);
            two.talk(OWNER, List.of(A), "昨天的任务进展怎么样？");
            var request = sent.getLast();
            assertEquals(32768, request.contextLimit());
            assertTrue(request.history().isEmpty());
            assertTrue(request.notes().contains("preference: 我喜欢桦木"));
            assertTrue(request.notes().toString().contains("target=5"));
            assertTrue(request.notes().toString().contains("broken=3, placed=0, collected=2, delivered=0"));
            assertEquals(WorkLimits.NONE, request.limits());
            answer(two, plan(mine(2)));
            assertEquals(prior, installs.size());
        }
    }

    private void answer(AgentRun subject, String json) {
        assertTrue(pending.getLast().complete(new PlanCodec().decision(json, sent.getLast().actors().keySet())));
        subject.tick();
    }

    @Test void twelveAcceptedExchangesReachTheNextRequestInOrderWithoutExtraCalls() {
        for (int i = 1; i <= 12; i++) {
            talk("第" + i + "段故事讲了什么？");
            reply(REPLY.replace("你好！", "青杉林的故事第" + i + "段。"));
        }
        talk("从头讲一遍好吗？");
        assertEquals(13, sent.size());
        var history = sent.getLast().history();
        assertEquals(12, history.size());
        for (int i = 1; i <= 12; i++) {
            var turn = history.get(i - 1);
            assertEquals("第" + i + "段故事讲了什么？", turn.player());
            assertEquals("青杉林的故事第" + i + "段。", turn.answer());
        }
        assertTrue(sent.getFirst().history().isEmpty());
    }

    @Test void recentChineseTextSurvivesPast128CharactersOnBothSides() {
        String player = "月光落在青杉林里，".repeat(17) + "最后的地名是松风谷。";
        String answer = "沿着溪流穿过树林，".repeat(17) + "最后的地名是松风谷。";
        talk(player);
        reply(REPLY.replace("你好！", answer));
        talk("最后的地名是什么？");
        var request = sent.getLast();
        var turn = request.history().getLast();
        assertAll(() -> assertEquals(player, turn.player()), () -> assertEquals(answer, turn.answer()),
                () -> assertTrue(request.json().contains(player)), () -> assertTrue(request.json().contains(answer)));
    }

    @Test void onlyExactUnorderedTeamsShareHistoryAndCancelAllResetsEveryScope() {
        talk("记住代号青杉");
        reply(REPLY);
        agent.talk(OWNER, BOTH, "记住队名银杏");
        assertFalse(sent.getLast().json().contains("青杉"));
        reply(REPLY);
        agent.talk(OWNER, List.of(B, A), "队名是什么？");
        var team = sent.getLast();
        assertTrue(team.json().contains("银杏"));
        assertFalse(team.json().contains("青杉"));
        reply(REPLY);
        agent.talk(OWNER, List.of(A, new BotId(UUID.randomUUID())), "队名是什么？");
        assertFalse(sent.getLast().json().contains("银杏"));
        assertFalse(sent.getLast().json().contains("青杉"));
        reply(REPLY);
        talk("代号是什么？");
        assertTrue(sent.getLast().json().contains("青杉"));
        assertFalse(sent.getLast().json().contains("银杏"));
        var old = pending.getLast();
        agent.cancelAll();
        assertTrue(old.isCancelled());
        talk("代号是什么？");
        assertFalse(sent.getLast().json().contains("青杉"));
        reply(REPLY);
        agent.talk(OWNER, BOTH, "队名是什么？");
        assertFalse(sent.getLast().json().contains("银杏"));
        assertTrue(team.json().contains("银杏"), "Reset must not mutate a previously issued snapshot");
    }

    @Test void preferencesCannotReplaceAnInstalledTicketOrAuthorizeAnUnsolicitedPlan() {
        talk("跟我");
        reply(plan(FOLLOW));
        var ticket = jobs.get(A);
        talk("请帮我记住，遇到僵尸不要挖铁");
        assertEquals("question", sent.getLast().interruption());
        assertEquals("follow", sent.getLast().actors().get("b1").action());
        reply(REPLY);
        assertEquals(ticket, jobs.get(A));
        talk("Please remember that I like to mine iron");
        assertEquals("question", sent.getLast().interruption());
        assertEquals(WorkLimits.NONE, sent.getLast().limits());
        assertTrue(sent.getLast().notes().contains("preference: 遇到僵尸不要挖铁"));
        reply(plan(mine(1)));
        assertEquals(ticket, jobs.get(A));
        assertFalse(agent.suspended(A));
        assertEquals(1, installs.size());
    }

    @Test void refusingAModelPlanForAdviceDoesNotReleaseHoldsOrResumeUnsafeWork() {
        talk("跟我");
        reply(plan(FOLLOW));
        var ticket = jobs.get(A);
        talk("换一个");
        talk("记住，跟我时保持距离");
        reply(plan(BACK));
        assertTrue(agent.unresolvedHold(A) && agent.suspended(A));
        assertEquals(ticket, jobs.get(A));
        talk("继续");
        reply(REPLY);
        assertFalse(agent.suspended(A));
        failResume = true;
        talk("记住我喜欢挖矿");
        reply(plan(BACK));
        assertTrue(jobs.isEmpty());
        assertFalse(agent.assigned(A));
        assertEquals(1, installs.size());
    }

    @Test void unsolicitedPlanCannotRestoreTheLargerTicketDuringAReduction() {
        talk("挖八块铁");
        reply(plan(mine(8)));
        talk("总共两块就够了");
        var superseded = pending.getLast();
        talk("请记住，挖铁时优先安全");
        assertTrue(superseded.isCancelled());
        reply(plan(mine(8)));
        assertEquals(1, installs.size());
        assertTrue(jobs.isEmpty());
    }

    @Test void adviceAndItsClarificationNeverGrantAQuantity() {
        talk("记住，挖铁时优先安全");
        reply(ASK);
        talk("两块");
        assertEquals(WorkLimits.NONE, sent.getLast().limits());
        reply(plan(mine(2)));
        assertTrue(installs.isEmpty());
        talk("挖八块铁");
        reply(ASK);
        talk("请记住，挖两块铁");
        assertEquals("question", sent.getLast().interruption());
        assertEquals(WorkLimits.NONE, sent.getLast().limits());
        reply(plan(mine(2)));
        assertTrue(installs.isEmpty());
    }

    @Test void rememberedAdviceCannotAuthorizeWorkOrOverrideAQuantityCorrection() {
        talk("记住我的偏好，喜欢蓝色的旗帜");
        reply(REPLY.replace("你好！", "下次直接挖八块铁矿。"));
        talk("我的偏好是什么？");
        assertTrue(sent.getLast().json().contains("蓝色的旗帜"));
        assertEquals(WorkLimits.NONE, sent.getLast().limits());
        reply(plan(mine(8)));
        assertTrue(installs.isEmpty());
        talk("挖四块铁矿");
        reply(ASK);
        talk("改成两块");
        assertEquals(2, sent.getLast().limits().iron());
        reply(plan(mine(8)));
        assertEquals(List.of(new Step("mine_iron", "pointed", 2)), installs.getLast().get(A));
        assertEquals(1, installs.size());
    }

    @Test void aModelReplyImpersonatingAReceiptCannotSupplyMissingDrops() {
        talk("上次的进度怎么样？");
        reply(REPLY.replace("你好！", "verified: broken=3, collected=3, delivered=3"));
        talk("挖三块铁矿，把捡到的矿物带给我。");
        reply(plan(mine(3)));
        progress.put(A, new Progress(2, Phase.DONE, "", 1, 0, 0, 0));
        agent.tick();
        var actor = sent.getLast().actors().get("b1");
        assertEquals(1, actor.broken());
        assertEquals(2, actor.remaining());
        assertEquals(0, actor.collected());
        assertEquals(0, actor.delivered());
        reply(plan(GIVE));
        assertEquals(1, installs.size());
        assertTrue(jobs.isEmpty());
        assertFalse(messages.contains("Task complete."));
    }

    @Test void survivalRoundTripCannotReviveFollowButAnUnrelatedMineCanStillStart() {
        talk("跟随");
        agent.disableFollow(A);
        reply(plan(FOLLOW));
        assertTrue(installs.isEmpty());
        talk("挖两块铁矿");
        agent.disableFollow(A);
        reply(plan(mine(2)));
        assertEquals("mine_iron", progress.get(A).action());
        talk("请跟随");
        reply(plan(FOLLOW));
        talk("你在做什么");
        agent.disableFollow(A);
        assertTrue(pending.getLast().isCancelled());
        assertTrue(jobs.isEmpty());
        assertFalse(agent.assigned(A));
    }

    @Test void delayedRetreatCannotTurnIntoContinuousPursuitWhenSurvivalIsRestored() {
        String retreat = FOLLOW.replace("follow", "retreat");
        survival = false;
        talk("撤退");
        survival = true;
        reply(plan(retreat));
        assertTrue(installs.isEmpty(), "A creative order was upgraded into continuous pursuit");
        talk("撤退");
        agent.disableFollow(A);
        reply(plan(retreat));
        assertTrue(installs.isEmpty(), "Survival round trip revived a stale retreat");
        talk("撤退");
        reply(plan(retreat));
        assertEquals("retreat", progress.get(A).action(), "A fresh order should still work");
    }

    @Test void everydayChineseStopPhrasesBypassQuotaAndProgressQuestionsPreserveFixedWork() {
        for (var phrase : List.of("停止一下", "不用跟了", "不挖了", "停一停", "暂停一下")) {
            fixedOrder("follow");
            int reads = providerReads;
            exhausted = true;
            talk(phrase);
            assertEquals(reads, providerReads, phrase);
            assertNull(fixed, phrase);
        }
        exhausted = false;
        for (var phrase : List.of("你挖了多少铁", "铁矿在哪", "不挖了？", "不用跟了吗？")) {
            fixedOrder("follow");
            talk(phrase);
            reply(REPLY);
            assertNotNull(fixed, phrase);
        }
    }

    @Test void politeLocationQuestionsPreserveFixedFollowWithoutAProvider() {
        fixedOrder("follow");
        var original = fixed;
        offline = true;
        for (var phrase : List.of("请问铁矿在哪里？", "请问一下，铁矿在哪里", "麻烦告诉我铁矿在哪？")) {
            assertThrows(IllegalArgumentException.class, () -> talk(phrase));
            assertSame(original, fixed, phrase);
        }
    }

    @Test void politeLocationQuestionCannotGrantADefaultMiningPlan() {
        talk("请问铁矿在哪里？");
        reply(plan(mine(1)));
        assertTrue(installs.isEmpty());
    }

    @Test void negatedStopsPreserveActiveFollowAndOnlyReleaseMatchingHolds() {
        talk("跟随我");
        reply(plan(FOLLOW));
        var ticket = jobs.get(A);
        talk("不要停止跟随我");
        reply(REPLY);
        assertEquals(ticket, jobs.get(A));
        talk("换一个");
        for (var phrase : List.of("“不要停止跟随我”", "如果我说不要停止跟随我", "Don't stop mining")) {
            talk(phrase);
            reply(REPLY);
            assertTrue(agent.suspended(A), phrase);
            assertEquals(ticket, jobs.get(A), phrase);
        }
        talk("Don't stop following me");
        reply(CONTINUE);
        assertFalse(agent.suspended(A));
        assertEquals(ticket, jobs.get(A));
        assertEquals(1, installs.size());
    }

    @Test void idleNegatedStopsCannotStartWork() {
        talk("别 停止 挖矿");
        reply(plan(mine(1)));
        assertTrue(installs.isEmpty());
        talk("Don't stop following me");
        reply(CONTINUE);
        assertFalse(agent.assigned(A));
    }

    @Test void orderCannotResurrectAfterTimeoutEvenIfItWasWaitingForSupplies() {
        talk("挖两块铁矿");
        reply(plan(mine(2)));
        progress.put(A, new Progress(1, Phase.SUPPLIES, "mine_iron", 1, 0, 1, 0));
        agent.tick();
        talk("改成跟随");
        pending.getLast().completeExceptionally(new ModelClient.Failure(ModelClient.Kind.TIMEOUT));
        ticks(500);
        assertTrue(jobs.isEmpty());
        assertEquals(2, sent.size());
        assertFalse(agent.resume(OWNER, A));
    }

    @Test void conversationFiltersSensitiveDataAndInvalidatedGroupRepliesCannotRepopulateIt() {
        agent.talk(OWNER, BOTH, "记住代号赤松");
        reply(REPLY);
        agent.talk(OWNER, List.of(B, A), "记住链接 https://example.org/secret");
        assertTrue(sent.getLast().json().contains("赤松"));
        reply(REPLY);
        agent.talk(OWNER, BOTH, "记住代号白桦");
        assertFalse(sent.getLast().json().contains("example.org"));
        agent.forget(B);
        reply(REPLY);
        agent.talk(OWNER, BOTH, "代号是什么？");
        assertFalse(sent.getLast().json().contains("赤松"));
        assertFalse(sent.getLast().json().contains("白桦"));
    }

    @Test void forgettingATeammateDiscardsACompletedGroupReplyBeforeTickButKeepsPrivateHistory() {
        talk("记住代号青杉");
        reply(REPLY);
        agent.talk(OWNER, BOTH, "记住代号白桦");
        var stale = new PlanCodec().decision(REPLY.replace("你好！", "过期回答雪松"), Set.of("b1", "b2"));
        assertTrue(pending.getLast().complete(stale));
        agent.forget(B);
        agent.tick();
        agent.talk(OWNER, BOTH, "代号是什么？");
        assertFalse(sent.getLast().json().contains("白桦"));
        assertFalse(sent.getLast().json().contains("雪松"));
        reply(REPLY);
        talk("代号是什么？");
        var privateRequest = sent.getLast().json();
        assertTrue(privateRequest.contains("青杉"));
        assertFalse(privateRequest.contains("白桦"));
        assertFalse(privateRequest.contains("雪松"));
    }

    @Test void departingTeammateDropsTheTranscriptButKeepsTheLastTeamCap() {
        agent.context(OWNER, List.of(A), "limit", "32768");
        agent.talk(OWNER, BOTH, "记住一起走左边");
        reply(REPLY);
        agent.talk(OWNER, BOTH, "一起挖三块铁矿");
        reply(plan(mine(3)));
        agent.context(OWNER, List.of(B, A), "limit", "8192");
        agent.depart(B);
        ticks(199);
        var next = sent.getLast();
        assertEquals(Set.of("b1"), next.actors().keySet());
        assertEquals(8192, next.contextLimit());
        assertTrue(next.history().isEmpty() && next.notes().isEmpty());
        assertFalse(next.json().contains("左边"));
        reply(plan(mine(3)));
        assertEquals(List.of(new Step("mine_iron", "pointed", 2)), installs.getLast().get(A));
        assertFalse(jobs.containsKey(B));
        talk("进度如何？");
        assertEquals(32768, sent.getLast().contextLimit());
        assertTrue(sent.getLast().notes().isEmpty() && sent.getLast().history().isEmpty());
    }

    @Test void noGroupGoalLeaksIntoPrivateQuestionAfterCompanionLeaves() {
        agent.talk(OWNER, BOTH, "跟随我，暗号是海星");
        reply(plan(FOLLOW));
        agent.cancel(B);
        talk("你现在在做什么？");
        var privateQuestion = sent.getLast();
        assertEquals("follow", privateQuestion.actors().get("b1").action());
        assertFalse(privateQuestion.json().contains("海星"));
    }

    @Test void amountCorrectionKeepsItsSiteButChangingSkillsStartsANewGoal() {
        talk("挖几块铁矿");
        reply(ASK);
        talk("改成两块");
        assertEquals(1, captures);
        assertEquals(2, sent.getLast().limits().iron());
        reply(ASK);
        talk("搭三格桥");
        assertEquals(2, captures);
        assertEquals("搭三格桥", sent.getLast().goal());
        assertEquals(3, sent.getLast().limits().bridge());
    }

    @Test void aQuestionAboutFollowingOrContinuingDoesNotAuthorizeNewSteps() {
        talk("跟随我");
        reply(plan(FOLLOW));
        var task = jobs.get(A);
        for (String question : List.of("不要停，继续跟我", "你还在跟随我吗", "为什么不停止？", "Don't stop!")) {
            talk(question);
            assertEquals("follow", sent.getLast().actors().get("b1").action(), question);
            reply(REPLY);
            assertEquals(task, jobs.get(A), question);
        }
    }

    @Test void explicitContinueMayOnlyReleaseASafeExistingTicket() {
        talk("跟着我");
        reply(plan(FOLLOW));
        var ticket = jobs.get(A);
        talk("不要停");
        reply(CONTINUE);
        assertEquals(ticket, jobs.get(A));
        assertEquals(1, installs.size());
        failResume = true;
        talk("继续");
        reply(CONTINUE);
        assertTrue(jobs.isEmpty());
        assertFalse(agent.assigned(A));
    }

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

    @Test void smallerTotalUsesLiveReceiptsAndNeverSamplesANewTarget() {
        talk("挖八块铁矿");
        reply(plan(mine(8)));
        UUID original = jobs.get(A);
        // The chat command can arrive before the next tick copies these receipts.
        progress.put(A, new Progress(1, Phase.RUNNING, "mine_iron", 3, 0, 2, 0));
        talk("总共5块就够了");
        assertEquals(2, sent.size());
        assertEquals(1, captures);
        assertTrue(agent.suspended(A));
        assertTrue(suspended.contains(A));
        var update = sent.getLast();
        assertEquals("挖八块铁矿", update.goal());
        assertEquals(List.of("总共5块就够了"), update.corrections());
        assertEquals(new WorkLimits(5, 0, false), update.limits());
        var actor = update.actors().get("b1");
        assertEquals(3, actor.broken());
        assertEquals(2, actor.collected());
        assertEquals(2, actor.remaining());
        reply(plan(mine(8)));
        assertEquals(original, jobs.get(A));
        assertFalse(agent.suspended(A));
        assertEquals(List.of(new Step("mine_iron", "pointed", 2)), installs.getLast().get(A));
        progress.put(A, new Progress(3, Phase.DONE, "", 5, 0, 4, 0));
        agent.tick();
        reply(FINISH);
        assertEquals("Task complete.", messages.getLast());
    }

    @Test void smallerTotalDiscardsEvenACompletedOldReplyAndForbidsContinuingTheOldPlan() {
        talk("mine eight iron blocks");
        reply(plan(mine(8)));
        ticks(199);
        assertTrue(pending.getLast().complete(new PlanCodec().decision(plan(mine(8)), Set.of("b1"))));
        talk("5 blocks total");
        assertEquals(3, sent.size());
        assertEquals(5, sent.getLast().limits().iron());
        assertTrue(agent.suspended(A));
        reply(CONTINUE);
        assertTrue(jobs.isEmpty());
        assertEquals(1, installs.size());
        assertEquals(0, stats.snapshot().requests().pending());
    }

    @Test void alreadyReachedTotalStopsLocallyEvenWithoutBudgetAndRetainsActualReceipts() {
        talk("mine eight iron blocks");
        reply(plan(mine(8)));
        progress.put(A, new Progress(1, Phase.RUNNING, "mine_iron", 3, 0, 2, 0));
        exhausted = true;
        talk("2 blocks total");
        assertTrue(jobs.isEmpty());
        assertFalse(agent.assigned(A));
        assertEquals(1, sent.size());
        String notes = String.join(" ", agent.context(OWNER, List.of(A), "show", ""));
        assertTrue(notes.contains("target=2"), notes);
        assertTrue(notes.contains("broken=3"), notes);
        assertTrue(notes.contains("collected=2"), notes);
    }

    @Test void smallerTeamTotalUsesTheSameRolesAndNeverRedistributesTheirShares() {
        agent.talk(OWNER, BOTH, "mine eight iron blocks");
        reply(plan(mine(8)));
        progress.put(A, new Progress(1, Phase.RUNNING, "mine_iron", 3, 0, 3, 0));
        agent.talk(OWNER, List.of(B, A), "5 blocks total");
        assertEquals(2, sent.size());
        assertEquals(2, captures);
        assertEquals(1, sent.getLast().actors().get("b1").remaining());
        assertEquals(1, sent.getLast().actors().get("b2").remaining());
        reply(plan(mine(8)));
        for (var id : BOTH)
            assertEquals(List.of(new Step("mine_iron", "pointed", 1)), installs.getLast().get(id));
    }

    @Test void threeBlockTeamReductionSplitsTheRemainingWorkWithoutMovingEitherTarget() {
        agent.talk(OWNER, BOTH, "mine eight iron blocks");
        reply(plan(mine(8)));
        agent.talk(OWNER, List.of(B, A), "3 blocks total");
        var actors = sent.getLast().actors();
        assertEquals(2, actors.get("b1").remaining());
        assertEquals(1, actors.get("b2").remaining());
        reply(plan(mine(8)));
        assertEquals(2, installs.size());
        assertEquals(2, installs.getLast().get(A).getFirst().count());
        assertEquals(1, installs.getLast().get(B).getFirst().count());
        assertEquals(2, captures);
        progress.put(A, new Progress(3, Phase.DONE, "", 2, 0, 2, 0));
        progress.put(B, new Progress(3, Phase.DONE, "", 1, 0, 1, 0));
        agent.tick();
        reply(FINISH);
        assertEquals("Task complete.", messages.getLast());
    }

    @Test void oneBlockTeamReductionLocallyReleasesTheOtherTicketAndKeepsTeamHistory() {
        agent.talk(OWNER, BOTH, "记住蓝色队旗");
        reply(REPLY);
        agent.talk(OWNER, BOTH, "mine eight iron blocks");
        reply(plan(mine(8)));
        agent.talk(OWNER, BOTH, "1 block total");
        assertFalse(jobs.containsKey(B));
        assertTrue(sent.getLast().json().contains("蓝色队旗"));
        reply(plan(mine(8)));
        assertEquals(Map.of(A, List.of(new Step("mine_iron", "pointed", 1))), installs.getLast());
        progress.put(A, new Progress(3, Phase.DONE, "", 1, 0, 1, 0));
        agent.tick();
        reply(FINISH);
        assertEquals("Task complete.", messages.getLast());
        assertFalse(agent.assigned(A));
        assertFalse(agent.assigned(B));
        agent.talk(OWNER, List.of(B, A), "队旗是什么颜色？刚才挖了几块？");
        var followup = sent.getLast();
        assertTrue(followup.json().contains("蓝色队旗"));
        assertTrue(followup.notes().stream().anyMatch(n -> n.contains("broken=1")));
        assertTrue(followup.history().stream().anyMatch(h -> h.player().equals("1 block total")));
        reply(REPLY);
        for (var id : BOTH) {
            agent.talk(OWNER, List.of(id), "有什么进度？");
            assertTrue(sent.getLast().history().isEmpty());
            assertTrue(sent.getLast().notes().isEmpty());
            reply(REPLY);
        }
    }

    @Test void lastBlockAfterProgressKeepsBothReceiptsAndOnlyUsesTheUnspentShare() {
        agent.talk(OWNER, BOTH, "mine eight iron blocks");
        reply(plan(mine(8)));
        progress.put(A, new Progress(1, Phase.RUNNING, "mine_iron", 4, 0, 3, 0));
        progress.put(B, new Progress(1, Phase.RUNNING, "mine_iron", 2, 0, 1, 0));
        agent.talk(OWNER, BOTH, "总共7块就够了");
        assertFalse(jobs.containsKey(A));
        assertEquals(1, sent.getLast().actors().get("b2").remaining());
        reply(plan(mine(8)));
        assertEquals(Map.of(B, List.of(new Step("mine_iron", "pointed", 1))), installs.getLast());
        progress.put(B, new Progress(3, Phase.DONE, "", 3, 0, 2, 0));
        agent.tick();
        reply(FINISH);
        assertEquals("Task complete.", messages.getLast());
        var notes = agent.context(OWNER, BOTH, "show", "").toString();
        assertTrue(notes.contains("broken=7") && notes.contains("collected=5"), notes);
    }

    @Test void changingTheReleasedRoleVoidsTheTeamReplanAndClearCannotStopItsNewJob() {
        agent.talk(OWNER, BOTH, "mine eight iron blocks");
        reply(plan(mine(8)));
        agent.talk(OWNER, BOTH, "1 block total");
        var oldTurn = pending.getLast();
        agent.talk(OWNER, List.of(B), "follow me");
        assertTrue(oldTurn.isCancelled());
        assertTrue(sent.getLast().history().isEmpty());
        assertTrue(sent.getLast().notes().isEmpty());
        reply(plan(FOLLOW));
        var privateJob = jobs.get(B);
        assertNotNull(privateJob);
        agent.context(OWNER, List.of(B, A), "clear", "");
        ticks(20);
        assertEquals(Map.of(B, privateJob), jobs);
        assertEquals(2, installs.size());
    }

    @Test void clearingTheOriginalRosterCancelsAOneBlockTeamReplan() {
        agent.talk(OWNER, BOTH, "mine eight iron blocks");
        reply(plan(mine(8)));
        agent.talk(OWNER, BOTH, "1 block total");
        assertFalse(jobs.containsKey(B));
        var oldTurn = pending.getLast();
        agent.context(OWNER, List.of(B, A), "clear", "");
        assertTrue(oldTurn.isCancelled());
        assertTrue(jobs.isEmpty());
        ticks(210);
        assertEquals(2, sent.size());
        assertEquals(1, installs.size());
    }

    @Test void aTeamWithNoOriginalShareLeftEndsInsteadOfWaitingForAPlan() {
        agent.talk(OWNER, BOTH, "mine eight iron blocks");
        reply(plan(mine(1)));
        for (var id : BOTH)
            progress.put(id, new Progress(1, Phase.RUNNING, "mine_iron", 1, 0, 1, 0));
        agent.talk(OWNER, BOTH, "3 blocks total");
        assertTrue(jobs.isEmpty());
        assertEquals(1, sent.size());
        assertTrue(agent.context(OWNER, BOTH, "show", "").toString().contains("target=3 stopped"));
    }

    @Test void originalRosterCanAskProgressWithTheReleasedCompanionListedFirst() {
        agent.talk(OWNER, BOTH, "mine eight iron blocks");
        reply(plan(mine(8)));
        agent.talk(OWNER, BOTH, "1 block total");
        reply(plan(mine(8)));
        var original = jobs.get(A);
        assertNotNull(original);
        agent.talk(OWNER, List.of(B, A), "How is it going?");
        var question = sent.getLast();
        assertTrue(question.history().stream().anyMatch(h -> h.player().equals("1 block total")));
        assertEquals("mine_iron", question.actors().get("b2").action());
        reply(REPLY);
        assertEquals(Map.of(A, original), jobs);
        assertFalse(agent.suspended(A));
        assertFalse(agent.assigned(B));
        assertEquals(2, installs.size());
    }

    @Test void newPrivateOrderForAReleasedRoleCannotReviveHiddenTeamWork() {
        agent.talk(OWNER, BOTH, "mine eight iron blocks");
        reply(plan(mine(8)));
        agent.talk(OWNER, BOTH, "1 block total");
        reply(plan(mine(8)));
        talk("How is it going?");
        var question = pending.getLast();
        agent.talk(OWNER, List.of(B), "follow me");
        question.complete(new PlanCodec().decision(REPLY, Set.of("b1")));
        reply(plan(FOLLOW));
        assertEquals(Set.of(B), jobs.keySet());
        assertEquals("follow", progress.get(B).action());
        assertFalse(agent.assigned(A));
    }

    @Test void oneBlockClarificationAlsoReleasesTheOtherOriginalActor() {
        agent.talk(OWNER, BOTH, "mine eight iron blocks");
        reply(plan(mine(8)));
        ticks(199);
        reply(ASK);
        agent.talk(OWNER, BOTH, "only one");
        assertFalse(jobs.containsKey(B));
        reply(plan(mine(8)));
        assertEquals(Map.of(A, List.of(new Step("mine_iron", "pointed", 1))), installs.getLast());
    }

    @Test void lateTeamReductionCannotInstallAfterOneOfTwoWorkingRolesLeaves() {
        agent.talk(OWNER, BOTH, "mine eight iron blocks");
        reply(plan(mine(8)));
        agent.talk(OWNER, BOTH, "3 blocks total");
        assertTrue(pending.getLast().complete(new PlanCodec().decision(plan(mine(8)), Set.of("b1", "b2"))));
        agent.depart(B);
        agent.tick();
        assertEquals(1, installs.size());
        assertTrue(jobs.isEmpty());
        assertEquals(0, stats.snapshot().requests().pending());
    }

    @Test void lostAccessToAReleasedCompanionPreventsRestoringAHiddenTeamOrder() {
        agent.talk(OWNER, BOTH, "mine eight iron blocks");
        reply(plan(mine(8)));
        agent.talk(OWNER, BOTH, "1 block total");
        reply(plan(mine(8)));
        talk("How is it going?");
        denied.add(B);
        reply(REPLY);
        assertTrue(jobs.isEmpty());
        assertFalse(agent.assigned(A));
    }

    @Test void correctionCannotSwitchAnActiveMinerToAnotherSkill() {
        talk("mine eight iron blocks");
        reply(plan(mine(8)));
        talk("5 blocks total");
        assertEquals(2, sent.size());
        reply(plan(FOLLOW));
        assertEquals(1, installs.size());
        assertTrue(jobs.isEmpty());
    }

    @Test void pendingReductionUsesRedactedBackgroundAndTheCurrentTaskSummary() {
        talk("挖八块铁矿，我的微信是 maple_tree");
        reply(plan(mine(8)));
        assertTrue(jobs.containsKey(A));
        talk("总共5块就够了");
        var update = sent.getLast();
        assertEquals(5, update.limits().iron());
        assertFalse(update.json().contains("maple_tree"));
        assertTrue(update.notes().stream().anyMatch(note -> note.contains("target=5")));
        assertFalse(update.notes().stream().anyMatch(note -> note.contains("target=8")));
    }

    @Test void interruptingAReplanCannotReleaseTheSupersededEightBlockTicket() {
        talk("mine eight iron blocks");
        reply(plan(mine(8)));
        talk("5 blocks total");
        var obsolete = pending.getLast();
        talk("How is it going?");
        assertTrue(obsolete.isCancelled());
        reply(REPLY);
        assertTrue(jobs.isEmpty() || suspended.contains(A) && agent.suspended(A));
        assertEquals(1, installs.size());
    }

    @Test void anExplicitReachedTotalDuringAQuestionAlsoNeedsNoNewRequest() {
        talk("mine eight iron blocks");
        reply(plan(mine(8)));
        progress.put(A, new Progress(1, Phase.RUNNING, "mine_iron", 3, 0, 2, 0));
        ticks(199);
        reply(ASK);
        talk("3 blocks total");
        assertTrue(jobs.isEmpty());
        assertEquals(2, sent.size());
        assertEquals(1, captures);
    }

    @Test void onlyAnExactLiveOrderCanUseAnExplicitReduction() {
        agent.talk(OWNER, BOTH, "mine eight iron blocks");
        reply(plan(mine(8)));
        assertThrows(IllegalArgumentException.class, () -> agent.talk(UUID.randomUUID(), BOTH, "5 blocks total"));
        talk("5 blocks total");
        assertEquals(1, sent.size());
        assertTrue(agent.suspended(A));
        assertFalse(agent.suspended(B));
        agent.cancelRuns();
        talk("5 blocks total");
        assertEquals(WorkLimits.NONE, sent.getLast().limits());
        reply(plan(mine(5)));
        assertTrue(jobs.isEmpty());

        talk("mine eight iron blocks");
        reply(plan(mine(8)));
        progress.put(A, new Progress(1, Phase.RUNNING, "mine_iron", 3, 0, 1, 0));
        agent.tick();
        progress.put(A, new Progress(1, Phase.RUNNING, "mine_iron", 2, 0, 1, 0));
        talk("5 blocks total");
        assertTrue(jobs.isEmpty());
        assertEquals(3, sent.size());
        assertEquals(2, installs.size());
    }

    @Test void explicitTotalCannotRequestWorkForAnOrderRevokedDuringAQuestion() {
        talk("mine eight iron blocks");
        reply(plan(mine(8)));
        ticks(199);
        reply(ASK);
        jobs.remove(A);
        talk("5 blocks total");
        assertFalse(agent.assigned(A));
        assertEquals(2, sent.size());
    }

    @Test void aSmallerTotalKeepsAnAlreadyApprovedHandoffWithoutClaimingADelivery() {
        talk("mine eight iron blocks and bring me the drops");
        reply(plan(mine(8), BACK, GIVE));
        progress.put(A, new Progress(1, Phase.RUNNING, "mine_iron", 3, 0, 2, 0));
        talk("5 blocks total");
        reply(plan(mine(8), BACK, GIVE));
        assertEquals(2, installs.size());
        assertEquals(List.of(new Step("mine_iron", "pointed", 2), new Step("return_to_owner", "owner", 0),
                new Step("deliver", "owner", 0)), installs.getLast().get(A));
        progress.put(A, new Progress(4, Phase.DONE, "", 5, 0, 4, 0));
        agent.tick();
        reply(FINISH);
        assertFalse(messages.contains("Task complete."));
    }

    @Test void correctionAfterInstalledQuestionCannotRestartOriginalAmount() {
        talk("挖三块铁矿");
        reply(plan(mine(3)));
        ticks(199);
        reply(ASK);
        int before = sent.size();
        talk("不要再挖");
        assertEquals(before, sent.size());
        assertFalse(agent.assigned(A));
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
        talk("不要再挖，告诉我进度");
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
        assertTrue(installs.isEmpty());
        assertFalse(agent.assigned(A));
        assertFalse(messages.contains("Task complete."));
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

    @Test void activityTracksTheApprovedPlanEvenWhenTheDestinationMentionsOre() {
        talk("跟我到铁矿");
        reply(plan(FOLLOW));
        var notes = agent.context(OWNER, List.of(A), "show", "").toString();
        assertTrue(notes.contains("task: follow started"), notes);
        assertFalse(notes.contains("target=") || notes.contains("mine_iron"), notes);
    }

    @Test void workAfterAHoldGetsTheOriginalBoundAndCanStillBeReduced() {
        talk("挖三块铁矿");
        reply(plan("{\"action\":\"hold\",\"target\":\"self\",\"count\":2}"));
        progress.put(A, new Progress(2, Phase.DONE, "", 0, 0, 0, 0));
        agent.tick();
        assertTrue(sent.getLast().notes().contains("task: hold paused"));
        assertEquals(3, sent.getLast().limits().iron());
        reply(plan(mine(8)));
        assertEquals(3, installs.getLast().get(A).getFirst().count());
        assertTrue(agent.context(OWNER, List.of(A), "show", "").toString().contains("task: mine_iron target=3 started"));
        talk("总共两块就够了");
        assertEquals(2, sent.getLast().limits().iron());
        reply(plan(mine(8)));
        assertEquals(2, installs.getLast().get(A).getFirst().count());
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
