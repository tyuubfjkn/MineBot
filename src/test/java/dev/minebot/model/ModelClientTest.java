package dev.minebot.model;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import dev.minebot.command.Envelope;
import dev.minebot.model.ModelClient.Kind;
import dev.minebot.protocol.ProviderPair;
import dev.minebot.world.Observation;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import javax.net.ssl.SSLContext;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ModelClientTest {
    private static final UUID ADMIN = UUID.randomUUID();
    private static final UUID PLAYER = UUID.randomUUID();
    private static final String POLICY = """
            {"administrators":["%s"],"allowedPlayers":["%s"],"enableAI":true,
             "maxConcurrentRequests":1,"dailyRequestLimit":2,"maxOutputTokens":173}
            """.formatted(ADMIN, PLAYER);
    private static final String CANARY = UUID.randomUUID().toString();
    private static final IntentInput INPUT = IntentInput.from(new Envelope("Lime,Blue", "Lime, follow me. Blue, wait here."),
            new Observation(Vec3.ZERO, new Vec3(10002, 53, 10003), 0, 0, Map.of()));
    private static final String PLAN = """
            {"plans":{"b1":[{"action":"follow","target":"owner","count":0}],"b2":[{"action":"wait","target":"self","count":0}]}}""";
    private static final String REPLY = """
            {"choices":[{"message":{"content":"%s"}}]}""".formatted(PLAN.replace("\"", "\\\""));
    private static SSLContext tls;
    @TempDir Path dir;

    @BeforeAll static void certificate(@TempDir Path temp) throws Exception {
        tls = FakeEndpoint.tls(temp);
    }

    private ModelClient open(FakeEndpoint server, String policy) throws Exception {
        var file = Files.writeString(dir.resolve("policy.json"), policy);
        return ModelClient.open(file, dir.resolve("data"), () -> dir,
                () -> HttpClient.newBuilder().sslContext(server.context));
    }

    private void pair(String url, boolean verified) throws Exception {
        var id = UUID.randomUUID();
        Files.writeString(dir.resolve("provider.json"), """
                {"id":"%s","endpoint":"%s","model":"test-v1","verified":%s}
                """.formatted(id, url, verified));
        Files.writeString(dir.resolve("api-key"), id + "\n" + CANARY + "\n");
    }

    private void checkStatus(ModelClient client, String expected) {
        assertEquals(expected, client.status(ADMIN).orElseThrow());
        assertTrue(client.status(PLAYER).isEmpty());
        assertTrue(client.status(UUID.randomUUID()).isEmpty());
    }

    private ModelClient local(FakeEndpoint server, int limit, java.util.function.LongSupplier clock) {
        return ModelClient.local(PLAYER, server.url(), "test-v1", CANARY, limit,
                () -> HttpClient.newBuilder().sslContext(server.context), clock);
    }

    @Test void tokenDialectIsSelectedBeforeDispatchWithoutTryingTwoRequests() {
        var url = "https://api.openai.com/v1/chat/completions";
        var luna = ProviderPair.chatBody(java.net.URI.create(url), "gpt-6-luna", 512);
        assertEquals(512, luna.get("max_completion_tokens").getAsInt());
        assertFalse(luna.has("max_tokens"));
        assertEquals("none", luna.get("reasoning_effort").getAsString());
        var standard = ProviderPair.chatBody(java.net.URI.create(url), "gpt-4o-mini", 32);
        assertEquals(32, standard.get("max_completion_tokens").getAsInt());
        assertFalse(standard.has("reasoning_effort"));
        var custom = ProviderPair.chatBody(java.net.URI.create(url.replace(".com", ".com.invalid")), "demo", 32);
        assertEquals(32, custom.get("max_tokens").getAsInt());
        assertFalse(custom.has("max_completion_tokens"));
    }

    @Test void localRejectsInvalidSettingsWithoutEchoingThem() {
        String url = "https://127.0.0.1/v1/chat/completions";
        for (var bad : List.of(url.replace("https:", "http:"), url + "?" + CANARY, url + "#" + CANARY,
                url + " " + CANARY, "https://" + CANARY + "@127.0.0.1/path")) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> ModelClient.local(PLAYER, bad, "test", CANARY, 1));
            assertFalse(error.toString().contains(CANARY));
            assertNull(error.getCause());
        }
        for (var key : List.of("", " ", CANARY + "\n", "x".repeat(4097)))
            assertThrows(IllegalArgumentException.class, () -> ModelClient.local(PLAYER, url, "test", key, 1));
        assertThrows(IllegalArgumentException.class, () -> ModelClient.local(PLAYER, url, "a b", CANARY, 1));
        assertThrows(IllegalArgumentException.class, () -> ModelClient.local(PLAYER, url, CANARY, CANARY, 1));
        assertThrows(IllegalArgumentException.class, () -> ModelClient.local(PLAYER, url + "/" + CANARY, "a", CANARY, 1));
        assertThrows(IllegalArgumentException.class, () -> ModelClient.local(null, url, "test", CANARY, 1));
        assertThrows(IllegalArgumentException.class, () -> ModelClient.local(new UUID(0, 0), url, "test", CANARY, 1));
        for (int limit : List.of(0, -1, 1001))
            assertThrows(IllegalArgumentException.class, () -> ModelClient.local(PLAYER, url, "test", CANARY, limit));
        try (var client = ModelClient.local(PLAYER, url, "test", CANARY, 1000)) {
            assertEquals(1000, client.remaining());
            assertEquals(60_000, client.noResponseTimeoutMs());
        }
    }

    @Test void localOnlyChargesDispatch() throws Exception {
        var gate = new GateClock(1);
        var previous = System.setProperty("minebot.providerDir", dir.toString());
        try (var server = new FakeEndpoint(tls); var client = local(server, 2, gate)) {
            assertTrue(client.allowed(PLAYER));
            assertFalse(client.allowed(ADMIN));
            assertTrue(client.status(ADMIN).isEmpty());
            assertEquals("Configured, unverified", client.status(PLAYER).orElseThrow());
            var id = UUID.randomUUID();
            fails(client.submit(ADMIN, id, INPUT).toCompletableFuture(), Kind.DENIED, false);
            assertFalse(client.testConnection(ADMIN).toCompletableFuture().get(5, TimeUnit.SECONDS));
            var probe = client.testConnection(PLAYER).toCompletableFuture();
            assertTrue(gate.reached.await(5, TimeUnit.SECONDS));
            fails(send(client), Kind.BUSY, false);
            assertTrue(probe.cancel(true));
            assertEquals(2, client.remaining());
            assertTrue(server.requests.isEmpty());

            server.replies.add(new FakeEndpoint.Reply(503, CANARY, null, null));
            server.replies.add(new FakeEndpoint.Reply(200, REPLY, null, null));
            var first = client.submit(PLAYER, id, INPUT).toCompletableFuture();
            gate.release.countDown();
            fails(first, Kind.TEMPORARY, false);
            assertEquals(1, client.remaining());
            assertEquals(PLAN, client.submit(PLAYER, id, INPUT).toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertEquals(0, client.remaining());
            fails(send(client), Kind.BUDGET, false);
            assertFalse(client.testConnection(PLAYER).toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertEquals(2, server.requests.size());
            assertTrue(server.requests.remove().body().contains("b1, follow me. b2, wait here."));
        } finally {
            gate.release.countDown();
            if (previous == null) System.clearProperty("minebot.providerDir");
            else System.setProperty("minebot.providerDir", previous);
        }
        try (var files = Files.list(dir)) { assertTrue(files.findAny().isEmpty()); }
    }

    @Test void replacementUsesSameTlsAndKeyAndOffersManualReturnOnRejection() throws Exception {
        try (var server = new FakeEndpoint(tls); var client = local(server, 5, () -> 0);
             var next = client.replacement(PLAYER, client.settings(PLAYER), server.url(), "gpt-6-luna").get()) {
            assertTrue(server.requests.isEmpty());
            client.close();
            server.reply(404, CANARY, null);
            var result = next.probe(PLAYER).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertFalse(result.success());
            assertTrue(result.reason().contains("404"), result.reason());
            assertTrue(result.reason().contains("/minebot config model setup"), result.reason());
            assertFalse(result.reason().contains(CANARY));
            assertEquals(4, next.remaining());
            assertEquals(1, server.requests.size());
            var sent = server.requests.remove();
            assertEquals("Bearer " + CANARY, sent.bearer());
            assertFalse(sent.body().contains(CANARY));
            var json = JsonParser.parseString(sent.body()).getAsJsonObject();
            assertEquals("gpt-6-luna", json.get("model").getAsString());
            assertEquals("none", json.get("reasoning_effort").getAsString());
            assertEquals(32, json.get("max_completion_tokens").getAsInt());
            var settings = next.settings(PLAYER);
            assertEquals("test-v1", settings.previous());
            try (var restored = next.replacement(PLAYER, settings, server.url(), settings.previous()).get()) {
                assertEquals("test-v1", restored.settings(PLAYER).model());
                assertEquals(4, restored.remaining());
                assertTrue(server.requests.isEmpty());
            }
        }
    }

    @Test void failedProbesExplainStageWithoutExposingBodyOrRetrying() throws Exception {
        try (var server = new FakeEndpoint(tls); var client = local(server, 8, () -> 0)) {
            for (int code : List.of(400, 404, 403))
                server.replies.add(new FakeEndpoint.Reply(code, CANARY, null, null));
            server.replies.add(new FakeEndpoint.Reply(200, "{\"choices\":[{\"message\":{\"content\":\"\"}}]}", null, null));
            server.replies.add(new FakeEndpoint.Reply(200, "{\"choices\":[{\"finish_reason\":\"length\"}]}", null, null));
            for (var expected : List.of("400", "404", "403", "empty", "length")) {
                var result = client.probe(PLAYER).toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertFalse(result.success());
                assertFalse(result.reason().contains(CANARY));
                assertTrue(result.reason().toLowerCase(java.util.Locale.ROOT).contains(expected), result.reason());
            }
            assertEquals(5, server.requests.size());
            assertEquals(3, client.remaining());
        }
    }

    @Test void testConnectionCountsAndRedacts() throws Exception {
        try (var server = new FakeEndpoint(tls); var other = new FakeEndpoint(tls);
             var client = local(server, 5, () -> 0)) {
            server.replies.add(new FakeEndpoint.Reply(401, CANARY, null, null));
            server.replies.add(new FakeEndpoint.Reply(307, CANARY, other.url(), null));
            server.replies.add(new FakeEndpoint.Reply(503, CANARY, null, null));
            server.replies.add(new FakeEndpoint.Reply(200, CANARY, null, null));
            server.replies.add(new FakeEndpoint.Reply(200,
                    "{\"choices\":[{\"message\":{\"content\":\"{\\\"decision\\\":\\\"reply\\\",\\\"message\\\":\\\"OK\\\"}\"}}]}", null, null));
            int left = 5;
            for (var expected : List.of("Authentication failed", "Connection failed", "Connection failed",
                    "Invalid response format")) {
                var result = client.probe(PLAYER).toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertFalse(result.success());
                assertEquals(expected, result.reason());
                assertEquals(expected, client.status(PLAYER).orElseThrow());
                assertEquals(--left, client.remaining());
            }
            assertTrue(client.testConnection(PLAYER).toCompletableFuture().get(5, TimeUnit.SECONDS));
            var exhausted = client.probe(PLAYER).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertFalse(exhausted.success());
            assertTrue(exhausted.reason().contains("No requests left"));
            assertEquals("Last request succeeded", client.status(PLAYER).orElseThrow());
            assertEquals(0, client.remaining());
            assertEquals(5, server.requests.size());
            assertTrue(other.requests.isEmpty());
            for (var request : server.requests) {
                assertTrue(("Bearer " + CANARY).equals(request.bearer()));
                assertFalse(request.body().contains(CANARY));
                var body = JsonParser.parseString(request.body()).getAsJsonObject();
                assertEquals(32, body.get("max_tokens").getAsInt());
                assertTrue(body.getAsJsonArray("messages").get(0).getAsJsonObject()
                        .get("content").getAsString().contains("\"decision\":\"reply\""));
            }
        }
    }

    @Test void localCloseCancelsOutstandingProbeAndRefusesNewWork() throws Exception {
        var hold = new CountDownLatch(1);
        try (var server = new FakeEndpoint(tls); var client = local(server, 2, () -> 0)) {
            server.replies.add(new FakeEndpoint.Reply(200, REPLY, null, hold));
            var pending = client.testConnection(PLAYER).toCompletableFuture();
            assertNotNull(server.requests.poll(5, TimeUnit.SECONDS));
            assertEquals(1, client.remaining());
            client.close();
            assertTrue(pending.isCancelled());
            assertFalse(client.allowed(PLAYER));
            assertEquals(0, client.remaining());
            fails(send(client), Kind.CLOSED, false);
            assertFalse(client.testConnection(PLAYER).toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertTrue(server.requests.isEmpty());
        } finally {
            hold.countDown();
        }
    }

    @Test void statusDoesNotSpend() throws Exception {
        try (var server = new FakeEndpoint(tls)) {
            pair(server.url(), false);
            try (var client = open(server, POLICY)) {
                for (int i = 0; i < 10; i++) checkStatus(client, "Configured, unverified");
                assertFalse(client.testConnection(PLAYER).toCompletableFuture().get(5, TimeUnit.SECONDS));
                assertFalse(client.testConnection(ADMIN).toCompletableFuture().get(5, TimeUnit.SECONDS));
                assertEquals(0, client.remaining());
                assertEquals(0, server.requests.size());
                assertFalse(Files.exists(dir.resolve("data/usage.json")));
                assertFalse(client.allowed(ADMIN));
                assertTrue(client.allowed(PLAYER));
            }
        }
    }

    @Test void dedicatedStatusUsesOnlyLastKnownDailyCountsAndRestrictsViewers() throws Exception {
        try (var server = new FakeEndpoint(tls)) {
            pair(server.url(), false);
            try (var client = open(server, POLICY.replace(":2,", ":5,"))) {
                var initial = client.dedicatedStatus(ADMIN, 17).orElseThrow();
                assertTrue(initial.contains("Interval 17s"), initial);
                assertTrue(initial.contains("Used unavailable") && initial.contains("Remaining unavailable"), initial);
                assertTrue(client.dedicatedStatus(PLAYER, 17).isEmpty());
                assertTrue(client.dedicatedStatus(null, 17).isEmpty());
                assertFalse(Files.exists(dir.resolve("data")));
                server.replies.add(new FakeEndpoint.Reply(401, CANARY, null, null));
                fails(send(client), Kind.AUTHENTICATION, false);
                var file = dir.resolve("data/usage.json");
                Files.writeString(file, "invalid");
                var cached = client.dedicatedStatus(ADMIN, 17).orElseThrow();
                assertTrue(cached.contains("Authentication failed") && cached.contains("Interval 17s"), cached);
                assertTrue(cached.contains("Used 1 / 5") && cached.contains("Remaining 4"), cached);
                assertFalse(cached.contains(CANARY) || cached.contains(server.url()));
                assertEquals(4, client.remaining());
                fails(send(client), Kind.BUDGET, false);
                assertTrue(client.dedicatedStatus(ADMIN, 17).orElseThrow().contains("Remaining unavailable"));
                assertEquals(1, server.requests.size());
            }
        }
    }

    @Test void dedicatedSnapshotExpiresAtUtcMidnightWithoutDispatch() {
        var clock = new Clock() {
            Instant now = Instant.parse("2026-12-31T23:59:59Z");
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return now; }
        };
        var policy = new ProviderConfig.Policy(Set.of(ADMIN), Set.of(PLAYER), 1, 3, 173, 5000, 60000);
        var budget = new Budget(dir, 3, clock);
        try (var client = new ModelClient(policy, null, null, budget, () -> 0)) {
            assertTrue(budget.tryAcquire(PLAYER, UUID.randomUUID()));
            assertEquals(2, client.remaining());
            clock.now = clock.now.plusSeconds(1);
            assertTrue(client.dedicatedStatus(ADMIN, 17).orElseThrow().contains("Used unavailable"));
            assertEquals(0, client.used());
            assertTrue(budget.tryAcquire(PLAYER, UUID.randomUUID()));
            assertEquals(2, client.remaining());
            assertTrue(client.dedicatedStatus(ADMIN, 17).orElseThrow().contains("Used 1 / 3"));
        }
    }

    private CompletableFuture<String> send(ModelClient client) {
        return client.submit(PLAYER, UUID.randomUUID(), INPUT).toCompletableFuture();
    }

    private void fails(CompletableFuture<?> result, Kind kind, boolean retryable) {
        var error = assertThrows(ExecutionException.class, () -> result.get(8, TimeUnit.SECONDS));
        var failure = assertInstanceOf(ModelClient.Failure.class, error.getCause());
        assertEquals(kind, failure.kind());
        assertEquals(retryable, failure.retryable());
        assertNull(failure.getCause());
        var logged = new java.io.StringWriter();
        error.printStackTrace(new java.io.PrintWriter(logged));
        assertFalse(logged.toString().contains(CANARY));
    }

    private static WorldSummary conversation() {
        var actor = new WorldSummary.Actor(17, 15, true, 1, 7, true, 1, 0, List.of());
        var role = new WorldSummary.Role(actor, "mine_iron", "running", 1, 0, 1, 0, 1);
        var history = new java.util.ArrayList<WorldSummary.Exchange>();
        for (int i = 0; i < 60; i++)
            history.add(new WorldSummary.Exchange(i + " " + "下一步去哪边？".repeat(80), "去河边吧。"));
        return new WorldSummary("继续吗？", List.of(), "", Map.of("b1", role),
                List.of(), List.of(), WorkLimits.NONE, history, "question");
    }

    @Test void capacityErrorShrinksTheNextRequestWithoutRetrying() throws Exception {
        try (var server = new FakeEndpoint(tls); var client = local(server, 3, () -> 0)) {
            var shot = conversation();
            server.reply(413, CANARY, null);
            fails(client.decide(PLAYER, UUID.randomUUID(), shot), Kind.CAPACITY, false);
            assertEquals(1, client.used());
            assertEquals(32768, client.contextCapacity());
            int first = server.requests.remove().body().length();
            assertTrue(server.requests.isEmpty());
            server.reply(400, "{\"error\":{\"code\":\"context_length_exceeded\"}}", null);
            fails(client.decide(PLAYER, UUID.randomUUID(), shot), Kind.CAPACITY, false);
            assertEquals(2, client.used());
            assertEquals(16384, client.contextCapacity());
            assertTrue(server.requests.remove().body().length() < first);
            server.reply(422, "{\"error\":{\"message\":\"This model's maximum context length is 8192 tokens.\"}}", null);
            fails(client.decide(PLAYER, UUID.randomUUID(), shot), Kind.CAPACITY, false);
            assertEquals(8192, client.contextCapacity());
            assertEquals(3, client.used());
            assertFalse(server.requests.remove().body().contains(CANARY));
            assertTrue(server.requests.isEmpty());
        }
    }

    @Test void onlyExplicitWindowSuffixesReduceAClientsInitialCeiling() throws Exception {
        try (var server = new FakeEndpoint(tls); var client = local(server, 3, () -> 0);
             var disabled = ModelClient.disabled()) {
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(server.url().getBytes(StandardCharsets.UTF_8)));
            assertEquals("", disabled.contextKey());
            assertEquals(digest, client.contextKey());
            assertTrue(client.sensitive("has " + CANARY));
            assertFalse(disabled.sensitive(CANARY));
            for (var entry : Map.of("demo-16K", 16384, "vendor/demo:8k", 8192, "demo_4k", 4096,
                    "demo-128k", 65536, "demo16k", 65536, "demo-3.5k", 65536, "demo-8k-v2", 65536,
                    "demo-2025-01-01", 65536).entrySet()) {
                try (var next = client.replacement(PLAYER, client.settings(PLAYER), server.url(), entry.getKey()).get()) {
                    assertEquals(entry.getValue(), next.contextCapacity(), entry.getKey());
                    assertEquals(digest, next.contextKey());
                }
            }
            assertTrue(server.requests.isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 422})
    void commaBeforeRequestedTokenCountIdentifiesOverflowWithoutACode(int status) throws Exception {
        try (var server = new FakeEndpoint(tls); var client = local(server, 3, () -> 0)) {
            var shot = conversation();
            for (String message : List.of("Maximum context length is 8192, but the model is unavailable.",
                    "Maximum context length is 8192, but you requested 8000 tokens.")) {
                server.reply(status, """
                        {"error":{"message":"%s"}}""".formatted(message), null);
                fails(client.decide(PLAYER, UUID.randomUUID(), shot), Kind.RESPONSE, false);
                assertEquals(65536, client.contextCapacity());
            }
            server.reply(status, """
                    {"error":{"message":"Maximum context length is 8192, but you requested 9000 tokens."}}""", null);
            fails(client.decide(PLAYER, UUID.randomUUID(), shot), Kind.CAPACITY, false);
            assertEquals(8192, client.contextCapacity());
            assertEquals(3, client.used());
            assertEquals(3, server.requests.size());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Maximum context length is 8192 tokens, but you requested 8000 tokens.",
            "Maximum context length is 8192 tokens, but you requested 8192 tokens.",
            "Maximum context length is 8192 tokens, but the model is unavailable."
    })
    void tokenUnitBeforeCommaDoesNotProveOverflow(String message) throws Exception {
        try (var server = new FakeEndpoint(tls); var client = local(server, 3, () -> 0)) {
            var shot = conversation();
            for (int status : List.of(400, 422)) {
                server.reply(status, """
                        {"error":{"message":"%s"}}""".formatted(message), null);
                fails(client.decide(PLAYER, UUID.randomUUID(), shot), Kind.RESPONSE, false);
                assertEquals(65536, client.contextCapacity());
            }
            assertEquals(2, client.used());
            assertEquals(2, server.requests.size());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"error\":{\"message\":\"This model's maximum context length is 8192 tokens.\"}}",
            "{\"error\":{\"message\":\"Maximum context length is 8192 tokens, but you requested 9000 tokens.\"}}",
            "{\"error\":{\"code\":\"context_length_exceeded\",\"message\":\"Maximum context window is 8,192 tokens.\"}}"
    })
    void reportedWindowBoundsTheNextExplicitRequestInOneStep(String rejection) throws Exception {
        try (var server = new FakeEndpoint(tls); var client = local(server, 3, () -> 0)) {
            var shot = conversation();
            server.reply(422, rejection, null);
            fails(client.decide(PLAYER, UUID.randomUUID(), shot), Kind.CAPACITY, false);
            assertEquals(8192, client.contextCapacity());
            assertEquals(1, client.used());
            assertEquals(1, server.requests.size());
            assertFalse(client.status(PLAYER).orElseThrow().contains("context length is"));
            assertFalse(client.status(PLAYER).orElseThrow().contains("context window is"));
            int prior = server.requests.remove().body().length();
            server.reply(200, """
                    {"choices":[{"message":{"content":"{\\"decision\\":\\"reply\\",\\"message\\":\\"OK\\"}"}}]}""", null);
            client.decide(PLAYER, UUID.randomUUID(), shot).get(5, TimeUnit.SECONDS);
            String body = server.requests.remove().body();
            assertTrue(body.length() < prior);
            var messages = JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("messages");
            String system = messages.get(0).getAsJsonObject().get("content").getAsString();
            String json = messages.get(1).getAsJsonObject().get("content").getAsString();
            assertTrue(ContextBudget.estimate(system) + ContextBudget.estimate(json) + 32 + 512 <= 8192);
            assertEquals(8192, client.contextCapacity());
            assertEquals(2, client.used());
            assertTrue(server.requests.isEmpty());
        }
    }

    @Test void invalidOrNonReducingHintsFallBackToHalvingOnConfirmedOverflow() throws Exception {
        try (var server = new FakeEndpoint(tls); var client = local(server, 5, () -> 0)) {
            var shot = conversation();
            for (String limit : List.of("8192.5", "0", "500", "8192", "999,999,999")) {
                int before = client.contextCapacity();
                server.reply(400, """
                        {"error":{"type":"context_length_exceeded","message":"Maximum context length is %s tokens."}}"""
                        .formatted(limit), null);
                fails(client.decide(PLAYER, UUID.randomUUID(), shot), Kind.CAPACITY, false);
                assertEquals(before / 2, client.contextCapacity());
            }
            assertEquals(5, client.used());
            assertEquals(5, server.requests.size());
        }
    }

    @Test void lateFeedbackForAnObsoleteWindowCannotShrinkTheNewOne() throws Exception {
        var gate = new GateClock(2);
        try (var server = new FakeEndpoint(tls)) {
            pair(server.url(), true);
            var policy = new ProviderConfig.Policy(Set.of(ADMIN), Set.of(PLAYER), 2, 2, 512, 5000, 60000);
            var http = HttpClient.newBuilder().sslContext(tls).version(HttpClient.Version.HTTP_1_1).build();
            try (var client = new ModelClient(policy, ProviderConfig.load(dir), http, new Budget(2), gate)) {
                var shot = conversation();
                server.reply(400, """
                        {"error":{"message":"Maximum context length is 8192 tokens."}}""", null);
                var pending = client.decide(PLAYER, UUID.randomUUID(), shot);
                assertTrue(gate.reached.await(5, TimeUnit.SECONDS));
                assertNotNull(server.requests.poll(5, TimeUnit.SECONDS));
                server.reply(422, """
                        {"error":{"message":"Maximum context length is 49152 tokens."}}""", null);
                fails(client.decide(PLAYER, UUID.randomUUID(), shot), Kind.CAPACITY, false);
                assertEquals(49152, client.contextCapacity());
                gate.release.countDown();
                fails(pending, Kind.CAPACITY, false);
                assertEquals(49152, client.contextCapacity());
                assertEquals(2, client.used());
            }
        } finally {
            gate.release.countDown();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 422})
    void invalidParameterIsNotEvidenceOfContextOverflow(int status) throws Exception {
        try (var server = new FakeEndpoint(tls); var client = local(server, 5, () -> 0)) {
            var shot = conversation();
            for (String message : List.of("Maximum context length is required", "Maximum context length is invalid",
                    "Maximum context length is a positive integer", "Maximum context length is 8192.5, expected an integer")) {
                server.reply(status, """
                        {"error":{"code":"invalid_parameter","message":"%s"}}""".formatted(message), null);
                fails(client.decide(PLAYER, UUID.randomUUID(), shot), Kind.RESPONSE, false);
                assertEquals(65536, client.contextCapacity());
            }
            server.reply(status, """
                    {"error":{"message":"The input exceeds the context window."}}""", null);
            fails(client.decide(PLAYER, UUID.randomUUID(), shot), Kind.CAPACITY, false);
            assertEquals(32768, client.contextCapacity());
            assertEquals(5, client.used());
            assertEquals(5, server.requests.size());
        }
    }

    @Test void unrelatedOversizedStalledAndCancelledErrorsCannotPoisonCapacity() throws Exception {
        var stall = new CountDownLatch(1);
        String context = """
                {"error":{"code":"context_length_exceeded","message":"Maximum context length is 8192 tokens."}}""";
        try (var server = new FakeEndpoint(tls); var client = local(server, 9, () -> 0)) {
            var shot = conversation();
            for (String body : List.of("context_length_exceeded", "{\"message\":\"context_length_exceeded\"}",
                    "{\"error\":{\"code\":\"invalid_model\",\"message\":\"Bad context field\"}}",
                    context + " ".repeat(9000), context + " extra")) {
                server.reply(400, body, null);
                fails(client.decide(PLAYER, UUID.randomUUID(), shot), Kind.RESPONSE, false);
                assertEquals(65536, client.contextCapacity());
                assertNotNull(server.requests.poll());
            }
            server.reply(422, context, stall);
            fails(client.decide(PLAYER, UUID.randomUUID(), shot), Kind.RESPONSE, false);
            assertNotNull(server.requests.poll());
            server.reply(400, context, stall);
            var cancelled = client.decide(PLAYER, UUID.randomUUID(), shot);
            assertNotNull(server.requests.poll(5, TimeUnit.SECONDS));
            assertTrue(cancelled.cancel(true));
            stall.countDown();
            server.reply(503, context, null);
            fails(client.decide(PLAYER, UUID.randomUUID(), shot), Kind.TEMPORARY, false);
            assertEquals(65536, client.contextCapacity());
            assertEquals(8, client.used());
            assertEquals(1, server.requests.size());
        } finally {
            stall.countDown();
        }
    }

    @Test void noProviderAccessWithMissingOrUnsafePolicy() throws Exception {
        for (var policy : List.of("{}", POLICY.replace("true", "false"), POLICY.replace("true", "\"true\""),
                POLICY.replace(":173", ":0"), POLICY.replace(":1,", ":0,"),
                POLICY.replace(":2,", ":0,"), POLICY.replace(":2,", ":1.2,"),
                POLICY.replace("\"dailyRequestLimit\":2,", ""), POLICY.replace(":2,", ":\"2\","),
                POLICY.replace(":2,", ":2,\"dailyRequestLimit\":1,"),
                POLICY.replace(PLAYER.toString(), "1-1-1-1-1"), POLICY.replace(PLAYER.toString(), ""))) {
            var path = Files.writeString(dir.resolve("policy.json"), policy);
            try (var client = ModelClient.open(path, dir.resolve("data"),
                    () -> fail("Provider path touched"), () -> fail("HTTP initialized"))) {
                assertFalse(client.allowed(PLAYER));
                fails(send(client), Kind.DISABLED, false);
            }
        }
        assertFalse(Files.exists(dir.resolve("data")));
    }

    @Test void missingMismatchedAndInsecureProvidersStayDisabled() throws Exception {
        try (var server = new FakeEndpoint(tls)) {
            for (var invalid : List.of("missing", "mismatch", "extra", "insecure", "query", "duplicate")) {
                var key = dir.resolve("api-key");
                pair(server.url(), true);
                switch (invalid) {
                    case "missing" -> Files.delete(key);
                    case "mismatch" -> Files.writeString(key, UUID.randomUUID() + "\n" + CANARY + "\n");
                    case "extra" -> Files.writeString(key, Files.readString(key) + "x\n");
                    case "insecure" -> pair(server.url().replace("https:", "http:"), true);
                    case "query" -> pair(server.url() + "?debug=true", true);
                    case "duplicate" -> {
                        var file = dir.resolve("provider.json");
                        Files.writeString(file, Files.readString(file).replace("{", "{\"verified\":true,"));
                    }
                }
                try (var client = open(server, POLICY)) {
                    checkStatus(client, "Not configured");
                    fails(send(client), Kind.DISABLED, false);
                }
            }
            assertTrue(server.requests.isEmpty());
        }
    }

    @Test void sendsOnlyMaskedAssignmentsAndHonorsTheTokenCeiling() throws Exception {
        try (var server = new FakeEndpoint(tls)) {
            pair(server.url(), false);
            server.replies.add(new FakeEndpoint.Reply(200, REPLY, null, null));
            try (var client = open(server, POLICY)) {
                fails(client.submit(ADMIN, UUID.randomUUID(), INPUT).toCompletableFuture(), Kind.DENIED, false);
                assertEquals(PLAN, send(client).get(8, TimeUnit.SECONDS));
                checkStatus(client, "Last request succeeded");
            }
            assertEquals(1, server.requests.size());
            var req = server.requests.remove();
            assertEquals("POST", req.method());
            assertTrue(("Bearer " + CANARY).equals(req.bearer()));
            var body = JsonParser.parseString(req.body()).getAsJsonObject();
            assertEquals("test-v1", body.get("model").getAsString());
            assertEquals(173, body.get("max_tokens").getAsInt());
            var messages = body.getAsJsonArray("messages");
            assertEquals("system", messages.get(0).getAsJsonObject().get("role").getAsString());
            var instructions = messages.get(0).getAsJsonObject().get("content").getAsString();
            // Pin the measured two-role system message, including whitespace and masked role order.
            assertEquals("a537913c64a1f679f7afc73f0037a763e2a46327938c3ca2f3007576c485e59f",
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                            .digest(instructions.getBytes(StandardCharsets.UTF_8))));
            try (var resource = ModelClient.class.getResourceAsStream("/prompts/legacy-intent-en.txt")) {
                assertNotNull(resource);
                assertEquals(new String(resource.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n").stripTrailing()
                        + " b1, b2", instructions);
            }
            assertEquals("b1, follow me. b2, wait here.", messages.get(1).getAsJsonObject().get("content").getAsString());
            for (var hidden : List.of(CANARY, "Blue", "Lime", "10002", "10003", PLAYER.toString(), ADMIN.toString()))
                assertFalse(req.body().contains(hidden));
            pair(server.url(), false);
            try (var rotated = open(server, POLICY)) { checkStatus(rotated, "Configured, unverified"); }
            pair(server.url(), true);
            try (var verified = open(server, POLICY)) { checkStatus(verified, "Last request succeeded"); }
            assertTrue(server.requests.isEmpty());
        }
    }

    @Test void errorsCannotLeakOrRedirect() throws Exception {
        try (var server = new FakeEndpoint(tls); var other = new FakeEndpoint(tls)) {
            pair(server.url(), false);
            try (var client = open(server, POLICY.replace(":2,", ":12,"))) {
                for (int code : List.of(401, 403, 429, 307, 308, 400, 503, 200)) {
                    server.replies.add(new FakeEndpoint.Reply(code, CANARY, other.url(), null));
                    fails(send(client), switch (code) {
                        case 401, 403 -> Kind.AUTHENTICATION;
                        case 429 -> Kind.RATE_LIMITED;
                        case 503 -> Kind.TEMPORARY;
                        default -> Kind.RESPONSE;
                    }, false);
                    checkStatus(client, switch (code) {
                        case 401, 403 -> "Authentication failed";
                        case 429 -> "Rate limited";
                        default -> "Connection failed";
                    });
                }
            }
            assertEquals(8, server.requests.size());
            assertTrue(other.requests.isEmpty());
        }
    }

    @Test void refusedConnectionIsBoundedAndCharged() throws Exception {
        var server = new FakeEndpoint(tls);
        try (server) { pair(server.url(), false); }
        try (var client = open(server, POLICY.replace(":2,", ":1,"))) {
            fails(send(client), Kind.CONNECTION, true);
            checkStatus(client, "Connection failed");
            fails(send(client), Kind.BUDGET, false);
        }
    }

    @Test void prechargesRetriesAcrossRestartAndFailsClosedOnCorruption() throws Exception {
        try (var server = new FakeEndpoint(tls)) {
            pair(server.url(), true);
            var id = UUID.randomUUID();
            var file = dir.resolve("data/usage.json");
            for (int n = 1; n <= 2; n++) {
                server.replies.add(new FakeEndpoint.Reply(503, CANARY, null, null));
                try (var client = open(server, POLICY)) {
                    fails(client.submit(PLAYER, id, INPUT).toCompletableFuture(), Kind.TEMPORARY, false);
                }
                var json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
                assertEquals(n, json.get("requests").getAsInt());
                assertEquals(2, json.size());
            }
            try (var client = open(server, POLICY)) {
                fails(send(client), Kind.BUDGET, false);
                var status = client.dedicatedStatus(ADMIN, 7).orElseThrow();
                assertTrue(status.contains("Used 2 / 2") && status.contains("Remaining 0"), status);
            }
            Files.writeString(file, "{\"date\":\"2025-01-01\",\"requests\":-1}");
            try (var client = open(server, POLICY)) { fails(send(client), Kind.BUDGET, false); }
            assertEquals(2, server.requests.size());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"date\":[\"2000-01-01\"],\"requests\":2}",
            "{\"date\":[\"2026-12-31\"],\"requests\":1}",
            "{\"date\":\"2001-02-29\",\"requests\":1}",
            "{\"date\":\"2000-01-01\",\"date\":\"2026-12-31\",\"requests\":0}",
            "{\"date\":\"2000-01-01\",\"requests\":2,\"requests\":0}",
            "{\"date\":\"2000-01-01\",\"requests\":2147483648}",
            "{\"date\":\"2000-01-01\",\"requests\":[2]}",
            "{\"date\":\"2000-01-01\",\"requests\":1e0}",
            "{\"date\":\"2000-01-01\",\"requests\":-0}"
    })
    void malformedUsageNeverDispatchesOrRewrites(String usage) throws Exception {
        var clock = Clock.fixed(Instant.parse("2026-12-31T23:59:59Z"), ZoneOffset.UTC);
        var file = Files.writeString(dir.resolve("usage.json"), usage);
        var original = Files.readAllBytes(file);
        var budget = new Budget(dir, 2, clock);
        assertFalse(budget.tryAcquire(PLAYER, UUID.randomUUID(), () -> fail("unexpected dispatch")));
        assertArrayEquals(original, Files.readAllBytes(file));
    }

    @Test void utcBoundaryRollsForwardButClockRollbackNeverReopens() {
        var id = UUID.randomUUID();
        var clock = Clock.fixed(Instant.parse("2026-12-31T23:59:59Z"), ZoneOffset.ofHours(8));
        var first = new Budget(dir, 1, clock);
        assertTrue(first.tryAcquire(PLAYER, id));
        assertFalse(first.tryAcquire(PLAYER, id));
        assertTrue(new Budget(dir, 1, Clock.offset(clock, java.time.Duration.ofSeconds(1))).tryAcquire(PLAYER, id));
        assertFalse(first.tryAcquire(PLAYER, id));
    }

    @Test void stalledBodyTimesOutBusyIsImmediateAndCapacityRecovers() throws Exception {
        try (var server = new FakeEndpoint(tls)) {
            pair(server.url(), true);
            var hold = new CountDownLatch(1);
            server.replies.add(new FakeEndpoint.Reply(200, REPLY, null, hold));
            server.replies.add(new FakeEndpoint.Reply(200, REPLY, null, null));
            try (var client = open(server, POLICY.replace("{", "{\"noResponseTimeoutMs\":1500,"))) {
                assertEquals(1500, client.noResponseTimeoutMs());
                var pending = send(client);
                assertNotNull(server.requests.poll(5, TimeUnit.SECONDS));
                assertFalse(pending.isDone());
                assertTrue(Files.exists(dir.resolve("data/usage.json")));
                var busy = send(client);
                assertTrue(busy.isDone());
                fails(busy, Kind.BUSY, false);
                assertEquals(1, client.stats().snapshot().transports().pending());
                fails(pending, Kind.TIMEOUT, false);
                assertEquals(PLAN, send(client).get(5, TimeUnit.SECONDS));
                var count = client.stats().snapshot().transports();
                assertEquals(2, count.attempts());
                assertEquals(1, count.timeouts());
                assertEquals(1, count.failures());
                assertEquals(1, count.successes());
                assertEquals(0, count.pending());
                hold.countDown();
                checkStatus(client, "Last request succeeded");
                assertEquals(1, server.requests.size());
            } finally {
                hold.countDown();
            }
        }
    }

    @Test void malformedAndOversizedRepliesCannotBecomePlans() throws Exception {
        try (var server = new FakeEndpoint(tls)) {
            pair(server.url(), false);
            try (var client = open(server, POLICY.replace(":2,", ":20,"))) {
                var full = REPLY + " ".repeat(65536 - REPLY.length());
                server.replies.add(new FakeEndpoint.Reply(200, full, null, null));
                assertEquals(PLAN, send(client).get(5, TimeUnit.SECONDS));
                String complete = """
                        {"error":null,"usage":{"total_tokens":5},"choices":[
                        {"message":{"content":"hello"},"finish_reason":"stop"},{"finish_reason":"length"}]}""";
                server.replies.add(new FakeEndpoint.Reply(200, complete, null, null));
                assertEquals("hello", send(client).get(5, TimeUnit.SECONDS));
                byte[] malformed = complete.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                malformed[complete.indexOf("hello")] = (byte) 0xff;
                server.replies.add(new FakeEndpoint.Reply(200, malformed, null, null, 0));
                fails(send(client), Kind.RESPONSE, false);
                server.replies.add(new FakeEndpoint.Reply(201, complete, null, null));
                fails(send(client), Kind.RESPONSE, false);
                var invalid = List.of(full + " ", REPLY + "{}", REPLY.replace("{\"choices\"", "{\"choices\":[],\"choices\""),
                        REPLY.replace("\"message\"", "\"finish_reason\":\"length\",\"message\""),
                        complete.replace("\"stop\"", "null"),
                        complete.replace("\"stop\"", "\"length\",\"finish_reason\":\"stop\""),
                        complete.replace("\"error\":null", "\"error\":{},\"error\":null"),
                        complete.replace("\"content\"", "\"content\":null,\"cont\\u0065nt\""),
                        complete.replace("\"hello\"", "\"  \""),
                        complete.replace("5", "[".repeat(70) + "]".repeat(70)),
                        "{\"choices\":[{\"message\":{\"content\":42}}]}",
                        complete.replace("\"stop\"", "[\"stop\"]"));
                for (var bad : invalid) {
                    server.replies.add(new FakeEndpoint.Reply(200, bad, null, null));
                    fails(send(client), Kind.RESPONSE, false);
                    checkStatus(client, "Connection failed");
                }
                assertEquals(4 + invalid.size(), server.requests.size());
            }
        }
    }

    @Test void stalledUnauthorizedBodyDoesNotTriggerARetry() throws Exception {
        try (var server = new FakeEndpoint(tls)) {
            pair(server.url(), true);
            var hold = new CountDownLatch(1);
            server.replies.add(new FakeEndpoint.Reply(401, CANARY, null, hold));
            try (var client = open(server, POLICY.replace("{", "{\"noResponseTimeoutMs\":1500,"))) {
                fails(send(client), Kind.AUTHENTICATION, false);
                checkStatus(client, "Authentication failed");
                assertEquals(1, server.requests.size());
            } finally {
                hold.countDown();
            }
        }
    }

    @Test void parallelAttemptsCannotRaceTheLastAllowance() throws Exception {
        try (var server = new FakeEndpoint(tls)) {
            pair(server.url(), false);
            server.replies.add(new FakeEndpoint.Reply(200, REPLY, null, null));
            try (var client = open(server, POLICY.replace(":1,", ":6,").replace(":2,", ":1,"))) {
                var requests = java.util.stream.IntStream.range(0, 6).mapToObj(i -> send(client)).toList();
                int accepted = 0;
                for (var request : requests) {
                    try {
                        assertEquals(PLAN, request.get(8, TimeUnit.SECONDS));
                        accepted++;
                    } catch (ExecutionException refused) {
                        fails(request, Kind.BUDGET, false);
                    }
                }
                assertEquals(1, accepted);
                assertEquals(1, server.requests.size());
            }
        }
    }

    @Test void rejectsAnErrorDisguisedAsAnHttpSuccess() throws Exception {
        try (var server = new FakeEndpoint(tls)) {
            pair(server.url(), true);
            var bad = REPLY.replaceFirst("\\{", "{\"error\":{\"message\":\"" + CANARY + "\"},");
            server.replies.add(new FakeEndpoint.Reply(200, bad, null, null));
            try (var client = open(server, POLICY)) {
                fails(send(client), Kind.RESPONSE, false);
                checkStatus(client, "Connection failed");
            }
        }
    }

    @Test void prematureEofIsADisconnectEvenAfterSuccessHeaders() throws Exception {
        try (var server = new FakeEndpoint(tls)) {
            pair(server.url(), false);
            server.replies.add(new FakeEndpoint.Reply(200, REPLY, null, null, 5000));
            try (var client = open(server, POLICY)) {
                fails(send(client), Kind.CONNECTION, false);
                checkStatus(client, "Connection failed");
                assertEquals(1, server.requests.size());
            }
        }
    }

    /** Stop the worker at an exact dispatch boundary, independently of transport latency. */
    private static final class GateClock implements java.util.function.LongSupplier {
        final CountDownLatch reached = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        private final java.util.concurrent.atomic.AtomicInteger steps;
        private volatile Thread worker;

        GateClock(int steps) {
            this.steps = new java.util.concurrent.atomic.AtomicInteger(steps);
        }

        @Override public long getAsLong() {
            if (steps.decrementAndGet() == 0) {
                worker = Thread.currentThread();
                reached.countDown();
                while (release.getCount() > 0) {
                    try {
                        if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("Release worker");
                    } catch (InterruptedException ignored) {
                        // Cancellation must not release capacity while the worker still owns the transport.
                    }
                }
            }
            return System.nanoTime() / 1_000_000;
        }
    }

    private ModelClient timed(FakeEndpoint server, GateClock clock, int daily) throws Exception {
        pair(server.url(), false);
        var config = Files.writeString(dir.resolve("policy.json"), POLICY.replace(":2,", ":" + daily + ","));
        var policy = ProviderConfig.Policy.load(config);
        var http = HttpClient.newBuilder().sslContext(tls).version(HttpClient.Version.HTTP_1_1).build();
        var budget = new Budget(dir.resolve("data"), policy.daily(), Clock.systemUTC());
        return new ModelClient(policy, ProviderConfig.load(dir), http, budget, clock);
    }

    @Test void closingAnUndispatchedReservationSendsNothingAndCancelsItsReplacement() throws Exception {
        var gate = new GateClock(1);
        try (var server = new FakeEndpoint(tls); var client = timed(server, gate, 1)) {
            var first = send(client);
            assertTrue(gate.reached.await(5, TimeUnit.SECONDS));
            assertTrue(first.cancel(true));
            var discarded = send(client);
            assertTrue(discarded.cancel(true));
            var replacement = send(client);
            assertEquals(1, client.stats().snapshot().queued());
            client.close();
            assertTrue(replacement.isCancelled());
            gate.release.countDown();
            assertTrue(gate.worker.join(java.time.Duration.ofSeconds(5)));
            assertEquals(0, client.stats().snapshot().queued());
            assertEquals(0, client.stats().snapshot().transports().attempts());
            assertTrue(server.requests.isEmpty());
            var usage = dir.resolve("data/usage.json");
            assertEquals(0, JsonParser.parseString(Files.readString(usage)).getAsJsonObject().get("requests").getAsInt());
            server.replies.add(new FakeEndpoint.Reply(200, REPLY, null, null));
            try (var restarted = open(server, POLICY.replace(":2,", ":1,"))) {
                assertEquals(PLAN, send(restarted).get(5, TimeUnit.SECONDS));
            }
            assertEquals(1, server.requests.size());
        } finally {
            gate.release.countDown();
        }
    }

    @Test void cancelledReservationGivesBackTheLastRequestBeforeReplacement() throws Exception {
        var beforeDispatch = new GateClock(1);
        try (var server = new FakeEndpoint(tls); var client = timed(server, beforeDispatch, 1)) {
            server.replies.add(new FakeEndpoint.Reply(200, REPLY, null, null));
            var first = send(client);
            assertTrue(beforeDispatch.reached.await(5, TimeUnit.SECONDS));
            var usage = dir.resolve("data/usage.json");
            assertEquals(1, JsonParser.parseString(Files.readString(usage)).getAsJsonObject().get("requests").getAsInt());
            assertTrue(first.cancel(true));
            var replacement = send(client);
            beforeDispatch.release.countDown();
            assertEquals(PLAN, replacement.get(5, TimeUnit.SECONDS));
            assertEquals(1, server.requests.size());
            fails(send(client), Kind.BUDGET, false);
        } finally {
            beforeDispatch.release.countDown();
        }
    }

    @Test void cancelledWorkerRetainsCapacityUntilItCancelsTransport() throws Exception {
        var afterDispatch = new GateClock(2);
        var hold = new CountDownLatch(1);
        try (var server = new FakeEndpoint(tls); var client = timed(server, afterDispatch, 2)) {
            server.replies.add(new FakeEndpoint.Reply(200, REPLY, null, hold));
            server.replies.add(new FakeEndpoint.Reply(200, REPLY, null, null));
            var first = send(client);
            assertTrue(afterDispatch.reached.await(5, TimeUnit.SECONDS));
            assertNotNull(server.requests.poll(5, TimeUnit.SECONDS));
            assertTrue(first.cancel(true));
            var replacement = send(client);
            assertTrue(server.requests.poll(750, TimeUnit.MILLISECONDS) == null, "Overlapping HTTP requests after cancellation");
            assertFalse(replacement.isDone());
            fails(send(client), Kind.BUSY, false);
            afterDispatch.release.countDown();
            assertEquals(PLAN, replacement.get(5, TimeUnit.SECONDS));
            assertEquals(1, server.requests.size());
            fails(send(client), Kind.BUDGET, false);
            var s = client.stats().snapshot();
            assertEquals(2, s.transports().attempts());
            assertEquals(1, s.transports().cancellations());
            assertEquals(1, s.transports().successes());
            assertEquals(0, s.queued());
        } finally {
            hold.countDown();
            afterDispatch.release.countDown();
        }
    }

    @Test void cancellationAndShutdownDoNotWaitForTheProvider() throws Exception {
        try (var server = new FakeEndpoint(tls)) {
            pair(server.url(), false);
            var hold = new CountDownLatch(1);
            var client = open(server, POLICY);
            try (client) {
                for (int i = 0; i < 2; i++) {
                    server.replies.add(new FakeEndpoint.Reply(200, REPLY, null, hold));
                    var pending = send(client);
                    assertNotNull(server.requests.poll(5, TimeUnit.SECONDS));
                    if (i == 0) assertTrue(pending.cancel(true));
                    else client.close();
                    assertTrue(pending.isCancelled());
                }
                fails(send(client), Kind.CLOSED, false);
            } finally {
                hold.countDown();
            }
        }
    }
}
