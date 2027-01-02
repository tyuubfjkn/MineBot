package dev.minebot.model;

import com.google.gson.JsonParser;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static dev.minebot.model.WorldSummary.Event.*;

class AgentSummaryTest {
    private static WorldSummary.Role actor(boolean pickaxe) {
        var actor = new WorldSummary.Actor(16, 18, pickaxe, 4, 7, true, 2, 0, List.of(HOSTILE_NEARBY));
        return new WorldSummary.Role(actor, "mine_iron", "running", 1, 0, 1, 0, 2);
    }

    private static WorldSummary summary(Map<String, WorldSummary.Role> actors) {
        String goal = "挖三块铁矿，带回来。";
        return new WorldSummary(goal, List.of("先躲开危险"), "", actors, List.of(DAMAGED),
                List.of("started", "step_complete", "damaged", "blocked", "paused"), WorkLimits.parse(goal));
    }

    @Test void recentContextKeepsWholeUtterancesAndFiltersSensitiveUpdates() {
        String longText = "矿洞入口🪨".repeat(50) + "在河对面";
        var turns = new ArrayList<WorldSummary.Exchange>();
        for (int i = 0; i < 12; i++) turns.add(new WorldSummary.Exchange(i + " " + longText, longText));
        var suspended = new WorldSummary.Role(actor(true).actor(), "mine_iron", "running", 1, 0, 1, 0, 2,
                "avoid https://private.invalid");
        var snapshot = new WorldSummary("继续吗？", List.of("接着说", "小心 -12, 63, 29"), "入口在哪？",
                Map.of("b1", suspended), List.of(), List.of(), WorkLimits.NONE, turns, "question");
        turns.clear();
        assertEquals(12, snapshot.history().size());
        assertEquals(longText, snapshot.history().getLast().answer());
        assertEquals(List.of("接着说", "[redacted]"), snapshot.corrections());
        assertEquals("[redacted]", suspended.activeGoal());
        for (String sensitive : List.of("https://private.invalid", UUID.randomUUID().toString(), "/op me",
                "坐标 -12，63，29", "x=-12 y=63 z=29", "home X 12 Y 64 Z -37", "玩家名=Alice",
                "username: Carl", "player ID: Bob", "username Carl", "玩家 ID Alice",
                "IP 192.168.0.1", "private.invalid/path", "me@example.invalid", "＿".repeat(25)))
            assertEquals("[redacted]", WorldSummary.Exchange.context(longText + " " + sensitive));
        assertEquals("exactly 2", WorldSummary.Exchange.context("exactly 2"));
        String whole = "石".repeat(4096);
        assertEquals(whole, WorldSummary.Exchange.context(whole));
    }

    @Test void debugCoordinatesAndPlayerNamesNeverReturnInBackgroundOrCorrections() {
        for (String privateText : List.of("XYZ: 123.5 / 64.0 / -92.75", "−12.1/64/+42.2", "玩家 Alice",
                "玩家　Ａｌｉｃｅ", "Player Alice")) {
            var turn = new WorldSummary.Exchange("记住 " + privateText, "看到了 " + privateText);
            var snapshot = new WorldSummary("继续吗？", List.of("避开 " + privateText), "入口在哪？",
                    Map.of("b1", actor(true)), List.of(), List.of(), WorkLimits.NONE, List.of(turn), "question",
                    List.of("preference: " + privateText), 65536);
            assertEquals("[redacted]", snapshot.history().getFirst().player());
            assertEquals("[redacted]", snapshot.history().getFirst().answer());
            assertEquals(List.of("[redacted]"), snapshot.notes());
            assertEquals(List.of("[redacted]"), snapshot.corrections());
            assertFalse(snapshot.json().contains(privateText));
        }
        assertEquals("玩家正在过桥", WorldSummary.Exchange.context("玩家正在过桥"));
        assertEquals("The player can cross", WorldSummary.Exchange.context("The player can cross"));
    }

    @Test void retainedDialogueRejectsIdentifiersWhileKeepingGameplayAdvice() {
        for (var value : List.of("我的微信是 maple_123", "我的ＱＱ是12345", "叫我小明", "Call me Alice",
                "user alice_123", "player alice", "ＸＵＩＤ：123", "坐标 12、64、-37", "执行/tp Alice")) {
            var turn = new WorldSummary.Exchange(value, value);
            assertEquals("[redacted]", turn.player(), value);
            assertEquals("[redacted]", turn.answer(), value);
        }
        for (var value : List.of("Follow the player closely", "Player safety first", "优先保护玩家"))
            assertEquals(value, WorldSummary.Exchange.context(value));
    }

    @Test void lowercaseHandlesArePrivateEvenWithSurroundingProse() {
        for (var value : List.of("remember player alice is my teammate", "Please remember that user cedar helped me",
                "owner willow built my house", "I play with player hazel on weekends", "记住 player maple 是我队友",
                "preference: player robin is my friend", "记住 ｕｓｅｒ ｅｌｍ 是我队友",
                "remember player will is my teammate", "user may was our builder",
                "player to is my teammate", "remember player near likes stone")) {
            var turn = new WorldSummary.Exchange(value, value);
            assertEquals("[redacted]", turn.player(), value);
            assertEquals("[redacted]", turn.answer(), value);
        }
        for (var value : List.of("Remember Player safety first", "Please remember that player safety comes first",
                "Remember to follow the player closely", "The player can cross", "Player health is low",
                "The player will cross the bridge", "Follow the player to the bridge",
                "Stay near the player at the camp", "Find the player near a tower"))
            assertEquals(value, WorldSummary.Exchange.context(value));
    }

    @Test void groupCompressionRetainsEveryRoleAndOnlyBoundedResults() {
        var actors = new LinkedHashMap<String, WorldSummary.Role>();
        for (int i = 1; i <= 255; i++) actors.put("b" + i, actor(i != 255));
        var shot = summary(actors);
        actors.clear();
        String json = shot.json();
        var doc = JsonParser.parseString(json).getAsJsonObject();
        assertEquals("挖三块铁矿，带回来。", doc.get("goal").getAsString());
        assertEquals(4, doc.getAsJsonArray("recent").size());
        assertEquals(2, doc.getAsJsonArray("actors").size());
        var first = doc.getAsJsonArray("actors").get(0).getAsJsonObject();
        assertEquals(254, first.getAsJsonArray("ids").size());
        assertTrue(first.get("pickaxe").getAsBoolean());
        var last = doc.getAsJsonArray("actors").get(1).getAsJsonObject();
        assertEquals("b255", last.getAsJsonArray("ids").get(0).getAsString());
        assertFalse(last.get("pickaxe").getAsBoolean());
        assertEquals(2, first.get("remaining").getAsInt());
        assertTrue(json.contains("hostile_nearby"));
        assertTrue(json.contains("ore_A"));
        assertTrue(json.length() < 6000);
        assertThrows(IllegalArgumentException.class, () -> summary(Map.of(UUID.randomUUID().toString(), actor(false))));
    }

    @Test void sanitizedObservationActuallyReachesTheWorkerAndOnlyValidatedChoicesReturn(@TempDir Path dir) throws Exception {
        UUID owner = UUID.randomUUID();
        String canary = UUID.randomUUID().toString();
        try (var endpoint = new FakeEndpoint(FakeEndpoint.tls(dir));
             var client = ModelClient.local(owner, endpoint.url(), "fixture", canary, 3,
                     () -> HttpClient.newBuilder().sslContext(endpoint.context), () -> 0)) {
            for (boolean tool : new boolean[] {false, true}) {
                String decision = tool ? "reply" : "ask";
                var choice = "{\"decision\":\"" + decision + "\",\"message\":\"我看见了。\"}";
                endpoint.replies.add(new FakeEndpoint.Reply(200,
                        "{\"choices\":[{\"message\":{\"content\":" + new com.google.gson.JsonPrimitive(choice) + "}}]}", null, null));
                var run = UUID.randomUUID();
                var result = client.decide(owner, run, summary(Map.of("b1", actor(tool)))).get(5, TimeUnit.SECONDS);
                assertEquals("我看见了。", result.message());
                assertEquals(decision, result.kind().name().toLowerCase(Locale.ROOT));
                var body = endpoint.requests.remove().body();
                assertFalse(body.contains(canary) || body.contains(run.toString()) || body.contains(owner.toString()));
                var content = JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("messages")
                        .get(1).getAsJsonObject().get("content").getAsString();
                assertEquals(tool, JsonParser.parseString(content).getAsJsonObject().getAsJsonArray("actors")
                        .get(0).getAsJsonObject().get("pickaxe").getAsBoolean());
            }
            endpoint.replies.add(new FakeEndpoint.Reply(200, "{\"choices\":[{\"message\":{\"content\":\"/op @a\"}}]}", null, null));
            var failed = client.decide(owner, UUID.randomUUID(), summary(Map.of("b1", actor(true))));
            var error = assertThrows(java.util.concurrent.ExecutionException.class, () -> failed.get(5, TimeUnit.SECONDS));
            assertEquals(ModelClient.Kind.RESPONSE, assertInstanceOf(ModelClient.Failure.class, error.getCause()).kind());
            assertEquals(0, client.remaining());
        }
    }

    @Test void opaqueCredentialCannotEnterDialogueOrAnEchoedAnswer(@TempDir Path dir) throws Exception {
        UUID owner = UUID.randomUUID();
        String canary = UUID.randomUUID().toString();
        try (var endpoint = new FakeEndpoint(FakeEndpoint.tls(dir));
             var client = ModelClient.local(owner, endpoint.url(), "fixture", canary, 2,
                     () -> HttpClient.newBuilder().sslContext(endpoint.context), () -> 0)) {
            var leaked = "{\"decision\":\"reply\",\"message\":\"echo " + canary + "\"}";
            endpoint.replies.add(new FakeEndpoint.Reply(200,
                    "{\"choices\":[{\"message\":{\"content\":" + new com.google.gson.JsonPrimitive(leaked) + "}}]}", null, null));
            var actors = Map.of("b1", actor(true));
            var echo = client.decide(owner, UUID.randomUUID(), summary(actors));
            var failure = assertThrows(java.util.concurrent.ExecutionException.class, () -> echo.get(5, TimeUnit.SECONDS));
            assertFalse(failure.toString().contains(canary));
            assertFalse(endpoint.requests.remove().body().contains(canary));
            var sensitive = new WorldSummary("Check " + canary, List.of(), "", actors, List.of(), List.of(),
                    WorkLimits.parse("test"));
            var rejected = client.decide(owner, UUID.randomUUID(), sensitive);
            assertThrows(java.util.concurrent.ExecutionException.class, () -> rejected.get(5, TimeUnit.SECONDS));
            assertTrue(endpoint.requests.isEmpty());
            assertEquals(1, client.remaining());
        }
    }
}
