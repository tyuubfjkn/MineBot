package dev.minebot.admin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class SetupTest {
    private static final String FIRST = "https://one.invalid/v1/chat/completions";
    private static final String NEXT = "https://two.invalid:443/v1/chat/completions";
    private static final String CANARY = "fake-only-canary";
    private static final String REPLY = """
            {"choices":[{"message":{"content":"welcome"}}]}""";
    @TempDir Path root;

    @Test void adminProbeUsesTheSameTokenDialectAsTheGame() {
        var luna = Setup.probeBody(URI.create("https://api.openai.com/v1/chat/completions"), "gpt-6-luna");
        assertEquals(8, luna.get("max_completion_tokens").getAsInt());
        assertEquals("none", luna.get("reasoning_effort").getAsString());
        assertFalse(luna.has("max_tokens"));
        assertEquals("gpt-6-luna", luna.get("model").getAsString());
        assertEquals(1, luna.getAsJsonArray("messages").size());
        var compatible = Setup.probeBody(URI.create(FIRST), "fixture");
        assertEquals(8, compatible.get("max_tokens").getAsInt());
        assertFalse(compatible.has("reasoning_effort"));
    }

    @Test
    void rotateWithoutLeaking() throws Exception {
        var implicitProbes = new AtomicInteger();
        var initial = new Terminal(FIRST, "fixture", CANARY, "");
        assertEquals(0, Setup.run(root, initial, (uri, model, key) -> {
            implicitProbes.incrementAndGet();
            return true;
        }));
        assertEquals(0, implicitProbes.get());
        assertTrue(initial.transcript.contains("Configured, unverified"));
        assertTrue(initial.transcript.contains(FIRST));
        assertTrue(initial.transcript.contains("[hidden]"));
        assertTrue(initial.transcript.indexOf(FIRST) < initial.transcript.indexOf("[hidden]"));
        assertFalse(initial.transcript.contains(CANARY));
        assertArrayEquals(new char[CANARY.length()], initial.secret);
        var previous = activeConfig();
        assertFalse(previous.getFirst().contains(CANARY));
        assertTrue(previous.getFirst().contains("\"verified\":false"));

        var attempt = new Terminal(NEXT, "fixture-two", CANARY + "-new", "yes");
        var calls = new AtomicInteger();
        assertNotEquals(0, Setup.run(root, attempt, (uri, model, key) -> {
            calls.incrementAndGet();
            assertEquals(URI.create(NEXT), uri);
            assertEquals("fixture-two", model);
            assertArrayEquals((CANARY + "-new").toCharArray(), key);
            throw new IOException("Authorization: Bearer " + new String(key));
        }));
        assertEquals(1, calls.get());
        assertFalse(attempt.transcript.contains(CANARY));
        assertFalse(attempt.transcript.contains("Authorization"));
        assertTrue(attempt.transcript.contains("Connection failed"));
        assertArrayEquals(new char[attempt.secret.length], attempt.secret);
        assertEquals(previous, activeConfig());

        var sameKey = new Terminal(NEXT, "fixture", CANARY, "y");
        assertNotEquals(0, Setup.run(root, sameKey, (u, m, key) -> fail("cross-endpoint reuse")));
        assertEquals(previous, activeConfig());

        var success = new Terminal(NEXT, "fixture-two", "new-fake", "y");
        assertEquals(0, Setup.run(root, success, (u, m, key) -> true));
        assertTrue(success.transcript.contains("Last request succeeded"));
        var active = activeConfig();
        String id = active.getLast().lines().findFirst().orElseThrow();
        assertEquals(UUID.fromString(id).toString(), id);
        assertNotEquals(previous.getLast().lines().findFirst().orElseThrow(), id);
        assertEquals(id + "\nnew-fake\n", active.getLast());
        assertTrue(active.getFirst().contains("\"id\":\"" + id + "\""));
        assertTrue(active.getFirst().contains("\"endpoint\":\"" + NEXT + "\""));
        assertTrue(active.getFirst().contains("\"model\":\"fixture-two\""));
        assertTrue(active.getFirst().contains("\"verified\":true"));
        assertFalse(success.transcript.contains("new-fake"));
    }

    @Test
    void rejectsInvalidValuesAndIncompleteConfirmationBeforeDispatch() throws Exception {
        for (String endpoint : List.of("http://one.invalid", "https://x@one.invalid", "https://one.invalid?key=value",
                "https://one.invalid#part", "https:opaque", "https://one.invalid:65536/", "")) {
            rejectBeforeProbe(new Terminal(endpoint, "fixture", CANARY, "yes"));
        }
        for (String key : List.of("", " ", "two words", "a\r\nb")) {
            rejectBeforeProbe(new Terminal(FIRST, "fixture", key, "yes"));
        }
        rejectBeforeProbe(new Terminal(FIRST, "", CANARY, "yes"));
        rejectBeforeProbe(new Terminal(FIRST, "fixture", CANARY, null));
        rejectBeforeProbe(new Terminal(FIRST, "fixture", CANARY, "maybe"));
        try (var files = Files.list(root)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void mismatchedPairAndBusyDirectoryCannotDispatchOrOverwrite() throws Exception {
        SecretFiles.install(root, URI.create(FIRST), "fixture", CANARY.toCharArray());
        Path lock = Files.createFile(root.resolve(".setup.lock"));
        rejectBeforeProbe(new Terminal(FIRST, "fixture", "new-fake", "yes"));
        Files.delete(lock);
        Files.writeString(root.resolve("api-key"), UUID.randomUUID() + "\n" + CANARY + "\n");
        var previous = activeConfig();
        rejectBeforeProbe(new Terminal(FIRST, "fixture", "new-fake", "yes"));
        assertEquals(previous, activeConfig());
    }

    @Test
    void missingStagedProviderRollsBackTheFirstMove() throws Exception {
        SecretFiles.install(root, URI.create(FIRST), "fixture", CANARY.toCharArray());
        var previous = activeConfig();
        var staged = Files.writeString(root.resolve("staged"), "replacement");
        assertThrows(IOException.class, () -> SecretFiles.replace(root, staged, root.resolve("missing")));
        assertFalse(Files.exists(staged));
        assertEquals(previous, activeConfig());
    }

    @Test
    void backupCleanupFailureReportsCommittedPair() throws Exception {
        assertCommittedWithCleanupWarning(".previous-");
    }

    @Test
    void lockCleanupFailureReportsCommittedPair() throws Exception {
        assertCommittedWithCleanupWarning(".setup.lock");
    }

    private void assertCommittedWithCleanupWarning(String blocked) throws Exception {
        SecretFiles.install(root, URI.create(FIRST), "fixture", CANARY.toCharArray());
        var terminal = new Terminal(NEXT, "fixture", "new-fake", "yes");
        int result = Setup.run(root, terminal, (u, m, key) -> true, path -> {
            if (path.getFileName().toString().startsWith(blocked)) throw new IOException(CANARY);
            Files.deleteIfExists(path);
        });
        assertEquals(0, result);
        assertTrue(terminal.transcript.contains("Last request succeeded"));
        assertTrue(terminal.transcript.contains("New configuration is active"));
        assertTrue(terminal.transcript.contains("cleanup"));
        assertFalse(terminal.transcript.contains("Setup failed"));
        assertFalse(terminal.transcript.contains(CANARY));
        assertFalse(terminal.transcript.contains("new-fake"));
        var secret = Files.readAllLines(root.resolve("api-key"));
        var config = Files.readString(root.resolve("provider.json"));
        assertEquals("new-fake", secret.getLast());
        assertTrue(config.contains(NEXT));
        assertTrue(config.contains(secret.getFirst()));
        try (var entries = Files.list(root)) {
            assertTrue(entries.anyMatch(file -> file.getFileName().toString().startsWith(blocked)));
        }
    }

    @Test
    void refusesUnrelatedFilesWithoutWideningAccess() throws Exception {
        var unrelated = Files.writeString(root.resolve("unrelated"), "private");
        rejectBeforeProbe(new Terminal(FIRST, "fixture", CANARY, "yes"));
        assertEquals("private", Files.readString(unrelated));
        assertFalse(Files.exists(root.resolve("api-key")));
        assertPrivateIfUnix();
    }

    @Test
    void rejectsAccessAndInheritedAclNamesEvenWhenModeLooksPrivate() throws IOException {
        SecretFiles.requireNoAcl(new byte[0]);
        SecretFiles.requireNoAcl("security.selinux\0user.data\0".getBytes(StandardCharsets.US_ASCII));
        for (String acl : List.of("system.posix_acl_access", "system.posix_acl_default")) {
            byte[] names = ("security.selinux\0" + acl + "\0user.data\0").getBytes(StandardCharsets.US_ASCII);
            assertThrows(IOException.class, () -> SecretFiles.requireNoAcl(names));
        }
    }

    @Test
    void failedFirstProbeDoesNotEnableAccessOrWriteCredentials() throws Exception {
        var terminal = new Terminal(FIRST, "fixture", CANARY, "y");
        assertNotEquals(0, Setup.run(root, terminal, (u, m, key) -> false));
        assertTrue(terminal.transcript.contains("Connection failed"));
        assertPrivateIfUnix();
        try (var files = Files.list(root)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void hostileProviderRepliesHaveOnlyLocalStatusMessages() throws Exception {
        SecretFiles.install(root, URI.create(FIRST), "fixture", CANARY.toCharArray());
        var previous = activeConfig();
        String hostile = "{\"error\":\"Authorization: Bearer " + CANARY + "\"}";
        var statuses = Map.of(200, "Connection failed", 307, "Connection failed", 503, "Connection failed",
                400, "HTTP 400", 404, "HTTP 404", 401, "Authentication failed", 403, "HTTP 403", 429, "Rate limited");
        for (var status : statuses.entrySet()) {
            var terminal = new Terminal(NEXT, "fixture", "new-fake", "y");
            assertNotEquals(0, Setup.run(root, terminal, (u, m, key) ->
                    Setup.checkReply(status.getKey(), hostile.getBytes(StandardCharsets.UTF_8))));
            assertTrue(terminal.transcript.contains(status.getValue()));
            assertFalse(terminal.transcript.contains(CANARY));
            assertFalse(terminal.transcript.contains("Authorization"));
            assertEquals(previous, activeConfig());
        }
        String valid = "{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}";
        assertTrue(Setup.checkReply(200, valid.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void acceptsFirstCompleteChoiceAndOptionalMetadata() throws Exception {
        String reply = """
                {"error":null,"usage":{"total_tokens":8},"choices":[
                  {"finish_reason":"stop","message":{"content":"welcome"}},
                  {"finish_reason":"length","message":{"content":"other"}}]}""";
        var terminal = new Terminal(FIRST, "fixture", CANARY, "yes");
        assertEquals(0, Setup.run(root, terminal, (u, m, key) -> Setup.checkReply(200, reply.getBytes(UTF_8))));
        assertTrue(activeConfig().getFirst().contains("\"verified\":true"));
        assertFalse(Setup.checkReply(201, REPLY.getBytes(UTF_8)));
        assertTrue(Setup.checkReply(200, (REPLY + " ".repeat(65536 - REPLY.length())).getBytes(UTF_8)));
    }

    static Stream<byte[]> invalidReplies() {
        byte[] invalidUtf8 = REPLY.getBytes(UTF_8);
        invalidUtf8[REPLY.indexOf("welcome")] = (byte) 0xff;
        return Stream.concat(Stream.of(invalidUtf8), Stream.of(
                REPLY.replace("\"choices\"", "\"error\":\"Authorization: " + CANARY + "\",\"choices\""),
                REPLY.replace("\"message\"", "\"finish_reason\":\"length\",\"message\""),
                REPLY.replace("\"message\"", "\"finish_reason\":null,\"message\""),
                REPLY.replace("\"message\"", "\"finish_reason\":[\"stop\"],\"message\""),
                REPLY.replace("\"message\"", "\"finish_reason\":\"length\",\"finish_reason\":\"stop\",\"message\""),
                REPLY.replace("\"choices\"", "\"error\":{},\"error\":null,\"choices\""),
                REPLY.replace("\"content\"", "\"content\":null,\"cont\\u0065nt\""),
                REPLY.replace("\"choices\"", "\"usage\":[{\"n\":1,\"n\":2}],\"choices\""),
                REPLY.replace("\"choices\"", "\"usage\":" + "[".repeat(70) + "]".repeat(70) + ",\"choices\""),
                REPLY.replace("\"welcome\"", "[\"welcome\"]"), REPLY.replace("welcome", "  "),
                REPLY + " {}", REPLY + " ".repeat(65537 - REPLY.length()),
                REPLY.replace("\"choices\"", "/* bad */\"choices\"")
        ).map(text -> text.getBytes(UTF_8)));
    }

    @ParameterizedTest(name = "invalid reply {index}")
    @MethodSource("invalidReplies")
    void malformedSuccessNeverVerifiesOrReplacesThePair(byte[] reply) throws Exception {
        SecretFiles.install(root, URI.create(FIRST), "fixture", CANARY.toCharArray());
        var previous = activeConfig();
        var terminal = new Terminal(NEXT, "fixture", "new-fake", "yes");
        assertNotEquals(0, Setup.run(root, terminal, (u, m, key) -> Setup.checkReply(200, reply)));
        assertTrue(terminal.transcript.contains("Connection failed"));
        assertFalse(terminal.transcript.contains(CANARY));
        assertFalse(terminal.transcript.contains("Authorization"));
        assertFalse(terminal.transcript.contains("new-fake"));
        assertEquals(previous, activeConfig());
    }

    static Stream<String> invalidProviders() {
        return Stream.of(
                "\"model\":[\"fixture\"],\"verified\":false",
                "\"model\":12,\"verified\":false",
                "\"model\":\"fixture\",\"verified\":\"false\"",
                "\"model\":\"fixture\",\"verified\":null",
                "\"model\":\"fixture\"",
                "\"model\":\"fixture\",\"verified\":false,\"unexpected\":true",
                "\"model\":\"old\",\"model\":\"fixture\",\"verified\":false",
                "\"model\":\"fixture\",\"verified\":true,\"verified\":false",
                "\"endpoint\":\"" + NEXT + "\",\"model\":\"fixture\",\"verified\":false");
    }

    @ParameterizedTest(name = "invalid provider {index}")
    @MethodSource("invalidProviders")
    void invalidStoredProviderPreventsProbeAndRotation(String fields) throws Exception {
        SecretFiles.install(root, URI.create(FIRST), "fixture", CANARY.toCharArray());
        var id = activeConfig().getLast().lines().findFirst().orElseThrow();
        Files.writeString(root.resolve("provider.json"), """
                {"id":"%s","endpoint":"%s",%s}
                """.formatted(id, FIRST, fields));
        var previous = activeConfig();
        rejectBeforeProbe(new Terminal(NEXT, "fixture", "new-fake", "yes"));
        assertEquals(previous, activeConfig());
    }

    @Test
    void rejectsWrappedFieldsAndMatchingNilIdsBeforeProbe() throws Exception {
        SecretFiles.install(root, URI.create(FIRST), "fixture", CANARY.toCharArray());
        var pair = activeConfig();
        var id = pair.getLast().lines().findFirst().orElseThrow();
        String nil = new UUID(0, 0).toString();
        for (String value : List.of(id, FIRST, nil)) {
            String config = value.equals(nil) ? pair.getFirst().replace(id, nil)
                    : pair.getFirst().replace("\"" + value + "\"", "[\"" + value + "\"]");
            Files.writeString(root.resolve("provider.json"), config);
            if (value.equals(nil)) Files.writeString(root.resolve("api-key"), pair.getLast().replace(id, nil));
            var previous = activeConfig();
            rejectBeforeProbe(new Terminal(NEXT, "fixture", "new-fake", "yes"));
            assertEquals(previous, activeConfig());
        }
    }

    @Test
    void storedKeyMustUseTheSameExactLineFormatAsTheClient() throws Exception {
        SecretFiles.install(root, URI.create(FIRST), "fixture", CANARY.toCharArray());
        var key = activeConfig().getLast();
        for (String malformed : List.of(key.stripTrailing(), key.replace("\n", "\r\n"))) {
            Files.writeString(root.resolve("api-key"), malformed);
            var previous = activeConfig();
            rejectBeforeProbe(new Terminal(NEXT, "fixture", "new-fake", "yes"));
            assertEquals(previous, activeConfig());
        }
    }

    private void assertPrivateIfUnix() throws IOException {
        if (root.getFileSystem().supportedFileAttributeViews().contains("unix")) {
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(root)));
        }
    }

    private void rejectBeforeProbe(Terminal terminal) {
        assertNotEquals(0, Setup.run(root, terminal, (uri, model, key) -> fail("unexpected probe")));
        assertFalse(terminal.transcript.contains(CANARY));
    }

    private List<String> activeConfig() throws IOException {
        try (var files = Files.list(root)) {
            assertEquals(List.of("api-key", "provider.json"), files.map(p -> p.getFileName().toString()).sorted().toList());
        }
        return List.of(Files.readString(root.resolve("provider.json")), Files.readString(root.resolve("api-key")));
    }

    private static final class Terminal implements Setup.ConsoleIO {
        final List<String> lines = new ArrayList<>();
        final char[] secret;
        String transcript = "";

        Terminal(String endpoint, String model, String key, String confirmation) {
            lines.add(endpoint);
            lines.add(model);
            lines.add(confirmation);
            secret = key.toCharArray();
        }

        public String readLine(String prompt) {
            transcript += prompt;
            return lines.removeFirst();
        }

        public char[] readSecret() {
            transcript += "[hidden]";
            return secret;
        }

        public void print(String message) {
            transcript += message;
        }
    }
}
