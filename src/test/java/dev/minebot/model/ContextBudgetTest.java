package dev.minebot.model;

import com.google.gson.JsonParser;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ContextBudgetTest {
    private static final String OK = """
            {"choices":[{"message":{"content":"{\\"decision\\":\\"reply\\",\\"message\\":\\"OK\\"}"}}]}""";

    private static WorldSummary team(List<WorldSummary.Exchange> turns, boolean distinct) {
        var actors = new LinkedHashMap<String, WorldSummary.Role>();
        for (int i = 1; i <= 255; i++) {
            var actor = new WorldSummary.Actor(17, 19, true, 4, distinct ? i : 8, true, 2, 0, List.of());
            actors.put("b" + i, new WorldSummary.Role(actor, "mine_iron", "running", 1, 0, 1, 0, 2,
                    distinct ? "keep looking for the entrance ".repeat(35) : "mine three blocks"));
        }
        return new WorldSummary("挖三块铁矿", List.of("改成两块"), "哪一边？", actors,
                List.of(WorldSummary.Event.DAMAGED), List.of("started"), new WorkLimits(2, 0, false), turns, "question");
    }

    @Test void countsInnerEscapesAndBorrowedSharesAtExactBoundary() {
        assertEquals(1, ContextBudget.estimate("the"));
        assertEquals(5, ContextBudget.estimate("the river 8"));
        assertEquals(8, ContextBudget.estimate("中文🪨"));
        String system = "System instructions.";
        String quote = "\"\\中🪨".repeat(250);
        var turns = List.of(new WorldSummary.Exchange("old " + quote, "before"),
                new WorldSummary.Exchange("latest " + quote, "after"));
        var base = team(turns, false);
        var snapshot = new WorldSummary(base.goal(), base.corrections(), base.question(), base.actors(),
                base.events(), base.recent(), base.limits(), turns, base.interruption(), List.of("task: mine"), 16384);
        int exact = 32 + ContextBudget.estimate(system) + ContextBudget.estimate(snapshot.json()) + 2000;
        assertEquals(snapshot.json(), ContextBudget.fit(system, snapshot, exact, 2000));
        assertEquals(snapshot.json(1, 0), ContextBudget.fit(system, snapshot, exact - 1, 2000));
        assertEquals(snapshot.json(1, 0), ContextBudget.fit(system, snapshot, exact, 2001));
        assertEquals(snapshot.json(1, 0), ContextBudget.fit(system, snapshot, exact - 2000, 1));
        assertThrows(ModelClient.Failure.class, () -> ContextBudget.fit(system, snapshot, 65536, Integer.MAX_VALUE));
        assertEquals(2, snapshot.history().size());
    }

    @Test void distinctActorsKeepAllTheirProgressWhenHistoryMustShrink() {
        var base = team(List.of(), false);
        var actors = new LinkedHashMap<String, WorldSummary.Role>();
        var turns = new ArrayList<WorldSummary.Exchange>();
        for (int i = 1; i <= 255; i++) {
            var actor = new WorldSummary.Actor(17, 19, true, 4, i, true, 2, 0, List.of());
            actors.put("b" + i, new WorldSummary.Role(actor, "mine_iron", "running", 1, 0, 1, 0, 2));
            turns.add(new WorldSummary.Exchange(i + " " + "到河边吧".repeat(50), "好。"));
        }
        var notes = List.of("preference: 沿河走", "verified: broken=1, placed=0, collected=1, delivered=0");
        var snapshot = new WorldSummary(base.goal(), base.corrections(), base.question(), actors,
                base.events(), base.recent(), base.limits(), turns, "question", notes, 65536);
        String packed = ContextBudget.fit("instructions", snapshot, 65536, 512);
        var doc = JsonParser.parseString(packed).getAsJsonObject();
        assertTrue(doc.getAsJsonArray("history").size() < turns.size());
        assertEquals(snapshot.json(turns.size() - doc.getAsJsonArray("history").size(), 0), packed);
        assertEquals(notes.getLast(), doc.getAsJsonArray("notes").get(1).getAsString());
        var roster = doc.getAsJsonArray("actors");
        assertEquals(255, roster.size());
        for (int i = 0; i < roster.size(); i++) {
            var group = roster.get(i).getAsJsonObject();
            assertEquals("b" + (i + 1), group.getAsJsonArray("ids").get(0).getAsString());
            assertEquals(i + 1, group.get("ownerDistance").getAsInt());
            assertEquals(1, group.get("collected").getAsInt());
        }
    }

    @Test void workerUsesSmallerOfUserAndModelWindowWithNoExtraRequest(@TempDir Path dir) throws Exception {
        UUID owner = UUID.randomUUID();
        var turns = new ArrayList<WorldSummary.Exchange>();
        for (int i = 0; i < 120; i++) turns.add(new WorldSummary.Exchange(i + " " + "\"中\\🪨".repeat(55), "ok"));
        var base = team(turns, false);
        try (var endpoint = new FakeEndpoint(dir);
             var client = ModelClient.local(owner, endpoint.url(), "fixture-16k", UUID.randomUUID().toString(), 3,
                     () -> java.net.http.HttpClient.newBuilder().sslContext(endpoint.context), () -> 0)) {
            for (int limit : List.of(8192, 65536)) {
                var snapshot = new WorldSummary(base.goal(), base.corrections(), base.question(), base.actors(),
                        base.events(), base.recent(), base.limits(), turns, "question", List.of("task: mine_iron"), limit);
                endpoint.reply(200, OK, null);
                client.decide(owner, UUID.randomUUID(), snapshot).get(5, TimeUnit.SECONDS);
                String body = endpoint.requests.remove().body();
                assertTrue(body.getBytes(UTF_8).length < 512 * 1024);
                var messages = JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("messages");
                String system = messages.get(0).getAsJsonObject().get("content").getAsString();
                String json = messages.get(1).getAsJsonObject().get("content").getAsString();
                int window = Math.min(16384, limit);
                int input = window - window / 16 - 32 - ContextBudget.estimate(system);
                assertTrue(ContextBudget.estimate(json) <= input);
                var doc = JsonParser.parseString(json).getAsJsonObject();
                int first = turns.size() - doc.getAsJsonArray("history").size();
                assertEquals(snapshot.json(first, 0), json);
                assertTrue(ContextBudget.estimate(snapshot.json(first - 1, 0)) > input);
            }
            assertEquals(2, client.used());
            assertTrue(endpoint.requests.isEmpty());
        }
    }

    @Test void credentialsAreRejectedEvenInTurnsAndNotesThatWouldBeDropped(@TempDir Path dir) throws Exception {
        UUID owner = UUID.randomUUID();
        String secret = "fixture!canary";
        try (var endpoint = new FakeEndpoint(dir);
             var client = ModelClient.local(owner, endpoint.url(), "fixture", secret, 4,
                     () -> java.net.http.HttpClient.newBuilder().sslContext(endpoint.context), () -> 0)) {
            var base = team(List.of(), false);
            var retained = new WorldSummary.Exchange("新".repeat(3000), "answer");
            var dropped = new WorldSummary.Exchange("很久以前 " + secret, "earlier");
            for (var snapshot : List.of(
                    new WorldSummary("goal", List.of(), "", base.actors(), List.of(), List.of(), WorkLimits.NONE,
                            List.of(dropped, retained), "", List.of(), 8192),
                    new WorldSummary("goal", List.of(), "", base.actors(), List.of(), List.of(), WorkLimits.NONE,
                            List.of(retained), "", List.of("task: " + secret, "task: " + "新".repeat(3000)), 8192))) {
                var result = client.decide(owner, UUID.randomUUID(), snapshot);
                var rejected = assertThrows(java.util.concurrent.ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
                assertEquals(ModelClient.Kind.DENIED, assertInstanceOf(ModelClient.Failure.class, rejected.getCause()).kind());
            }
            assertEquals(0, client.used());
            assertTrue(endpoint.requests.isEmpty());
        }
    }

    @Test void nextExplicitRequestKeepsLatestChangeAndOrderedDialogueAtReducedCapacity(@TempDir Path dir)
            throws Exception {
        var turns = new ArrayList<WorldSummary.Exchange>();
        String route = "沿河经过\"石桥\\北侧\"🪨，绕开岩浆再去矿洞。".repeat(23);
        for (int i = 1; i <= 40; i++)
            turns.add(new WorldSummary.Exchange("路线 " + i + " " + route, "收到第 " + i + " 条路线。"));
        turns.add(new WorldSummary.Exchange("不要再走石桥，改走东岸。", "东岸的入口在哪边？"));
        var snapshot = team(turns, false);
        UUID owner = UUID.randomUUID();
        try (var endpoint = new FakeEndpoint(dir); var client = endpoint.local(owner, 3)) {
            endpoint.reply(400, """
                    {"error":{"message":"Maximum context length is 32,768, but you requested 47000 tokens."}}""", null);
            var rejected = client.decide(owner, UUID.randomUUID(), snapshot);
            var error = assertThrows(java.util.concurrent.ExecutionException.class, () -> rejected.get(5, TimeUnit.SECONDS));
            var failure = assertInstanceOf(ModelClient.Failure.class, error.getCause());
            assertEquals(ModelClient.Kind.CAPACITY, failure.kind());
            assertFalse(failure.retryable());
            assertEquals(1, client.used());
            assertEquals(32768, client.contextCapacity());
            assertEquals(1, endpoint.requests.size());
            endpoint.reply(200, OK, null);
            client.decide(owner, UUID.randomUUID(), snapshot).get(5, TimeUnit.SECONDS);
            assertEquals(2, client.used());
            assertEquals(2, endpoint.requests.size());

            for (int window : List.of(65536, 32768)) {
                var body = JsonParser.parseString(endpoint.requests.remove().body()).getAsJsonObject();
                var messages = body.getAsJsonArray("messages");
                String system = messages.get(0).getAsJsonObject().get("content").getAsString();
                String json = messages.get(1).getAsJsonObject().get("content").getAsString();
                int cost = ContextBudget.estimate(system) + ContextBudget.estimate(json) + 32;
                assertTrue(cost + Math.max(window / 16, body.get("max_tokens").getAsInt()) <= window);
                var doc = JsonParser.parseString(json).getAsJsonObject();
                assertEquals("挖三块铁矿", doc.get("goal").getAsString());
                assertEquals("改成两块", doc.getAsJsonArray("updates").get(0).getAsString());
                assertEquals(2, doc.get("maxIron").getAsInt());
                var actor = doc.getAsJsonArray("actors").get(0).getAsJsonObject();
                assertEquals("mine_iron", actor.get("action").getAsString());
                assertEquals(1, actor.get("collected").getAsInt());
                var history = doc.getAsJsonArray("history");
                if (window == 65536) {
                    assertTrue(cost > 32768);
                    assertEquals(turns.size(), history.size());
                } else {
                    assertTrue(history.size() > 6 && history.size() < turns.size());
                }
                int first = turns.size() - history.size();
                for (int i = 0; i < history.size() - 1; i++) {
                    int number = first + i + 1;
                    var turn = history.get(i).getAsJsonObject();
                    assertEquals("路线 " + number + " " + route, turn.get("player").getAsString());
                    assertEquals("收到第 " + number + " 条路线。", turn.get("answer").getAsString());
                }
                var latest = history.get(history.size() - 1).getAsJsonObject();
                assertEquals("不要再走石桥，改走东岸。", latest.get("player").getAsString());
                assertEquals("东岸的入口在哪边？", latest.get("answer").getAsString());
            }
        }
    }

    @Test void largeHistoryFitsAndDoesNotDropActors(@TempDir Path dir) throws Exception {
        var turns = new ArrayList<WorldSummary.Exchange>();
        String topic = "We went across the river and found the mine near the village. ".repeat(30);
        for (int i = 0; i < 40; i++) turns.add(new WorldSummary.Exchange(i + " " + topic, "I remember that."));
        String question = "他说\"去矿洞\\入口\"🪨".repeat(30);
        turns.add(new WorldSummary.Exchange(question, "在河边。"));
        var summary = team(turns, false);
        UUID owner = UUID.randomUUID();
        try (var endpoint = new FakeEndpoint(dir); var client = endpoint.local(owner, 2)) {
            endpoint.reply(200, OK, null);
            client.decide(owner, UUID.randomUUID(), summary).get(5, TimeUnit.SECONDS);
            String body = endpoint.requests.remove().body();
            var messages = JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("messages");
            String json = messages.get(1).getAsJsonObject().get("content").getAsString();
            assertTrue(json.getBytes(UTF_8).length > 65536);
            assertTrue(ContextBudget.estimate(json) + ContextBudget.estimate(messages.get(0).getAsJsonObject()
                    .get("content").getAsString()) + 32 + 4096 <= 65536);
            assertEquals(summary.json(), json);
            var doc = JsonParser.parseString(json).getAsJsonObject();
            var history = doc.getAsJsonArray("history");
            assertEquals(turns.size(), history.size());
            assertEquals(question, history.get(history.size() - 1).getAsJsonObject().get("player").getAsString());
            var team = doc.getAsJsonArray("actors").get(0).getAsJsonObject();
            assertEquals("b255", team.getAsJsonArray("ids").get(254).getAsString());
            assertEquals(1, team.get("collected").getAsInt());
            assertEquals("哪一边？", doc.get("lastQuestion").getAsString());
            assertEquals(2, doc.get("maxIron").getAsInt());
            var rejected = client.decide(owner, UUID.randomUUID(), team(List.of(), true));
            var error = assertThrows(java.util.concurrent.ExecutionException.class, () -> rejected.get(5, TimeUnit.SECONDS));
            assertEquals(ModelClient.Kind.CAPACITY, assertInstanceOf(ModelClient.Failure.class, error.getCause()).kind());
            assertTrue(client.status(owner).orElseThrow().contains("context"));
            assertEquals(65536, client.contextCapacity());
            assertEquals(1, client.remaining());
            assertTrue(endpoint.requests.isEmpty());
        }
    }
}
