package dev.minebot.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.minebot.metrics.RunStats;
import dev.minebot.protocol.ChatReply;
import dev.minebot.protocol.ProviderPair;
import dev.minebot.protocol.StrictJson;
import java.io.IOException;
import java.io.StringReader;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.net.ssl.SSLException;

/** One startup snapshot and one reusable HTTP client per server. Never accepts live game objects. */
public final class ModelClient implements AutoCloseable, AgentTransport {
    public enum Kind {
        DISABLED, DENIED, BUSY, BUDGET, CLOSED, AUTHENTICATION, RATE_LIMITED, RESPONSE,
        CONNECTION, TIMEOUT, TEMPORARY, CAPACITY
    }

    /** No URL, response body, headers or underlying exception may cross this boundary. */
    public static final class Failure extends RuntimeException {
        private final Kind kind;
        private final String detail;
        Failure(Kind kind) {
            this(kind, "");
        }
        private Failure(Kind kind, String detail) {
            super(kind.name(), null, false, false);
            this.kind = kind;
            this.detail = detail;
        }
        public Kind kind() { return kind; }
        public String explanation() {
            if (!detail.isEmpty()) return detail;
            return switch (kind) {
                case AUTHENTICATION -> "HTTP 401: Authentication failed. Check the API key.";
                case RATE_LIMITED -> "HTTP 429: Rate limited. Check provider quota and request frequency.";
                case BUDGET -> "No requests left. Check the session or server daily limit.";
                case TIMEOUT -> "The provider timed out.";
                case CONNECTION, TEMPORARY -> "Cannot reach the provider.";
                case RESPONSE -> "Invalid response format or unauthorized plan.";
                case CAPACITY -> "Current instructions and group progress exceed the model context. Shorten the task or select fewer companions.";
                case BUSY -> "Model busy. Try again shortly.";
                default -> "AI unavailable. Check the model settings.";
            };
        }
        public boolean retryable() {
            return kind == Kind.CONNECTION && detail.isEmpty();
        }
    }

    private static final String INSTRUCTIONS = instructions("legacy-intent-en.txt");
    private static final String AGENT = instructions("intent-en.txt");
    private static final String SUCCESS = "Last request succeeded";
    private static final int ERROR_BYTES = 8192;
    private static final int ERROR_WAIT_MS = 500;
    private static final int MIN_WINDOW = 1024;
    private static final String TOKEN_COUNT = "[1-9]\\d{0,8}(?:,\\d{3}){0,2}";
    private static final Pattern REPORTED_WINDOW = Pattern.compile(
            "\\bmaximum context (?:length|window) is (?<limit>" + TOKEN_COUNT + ")(?: tokens?)?"
            + "(?:[.!;](?=\\s|$)|$|, but you requested (?<requested>" + TOKEN_COUNT + ") tokens?\\b)");
    private final ProviderConfig.Policy policy;
    private final ProviderPair provider;
    private final String contextKey;
    private volatile int contextCapacity;
    private final UUID revision = UUID.randomUUID();
    private final String previous;
    private final HttpClient http;
    private final Budget budget;
    private final LongSupplier millis;
    private final RunStats stats = new RunStats();
    private final Set<Attempt> active = new HashSet<>();
    private volatile String status;
    private volatile boolean closed;

    private static String instructions(String name) {
        try (var resource = ModelClient.class.getResourceAsStream("/prompts/" + name)) {
            if (resource == null) return null;
            var prompt = new String(resource.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n").stripTrailing();
            return prompt.isEmpty() ? null : prompt + " ";
        } catch (IOException unavailable) {
            return null;
        }
    }

    /** Disabled by default, with no network client or quota store. */
    public static ModelClient disabled() {
        var policy = new ProviderConfig.Policy(Set.of(), Set.of(), 0, 0, 0, 5000, 60000);
        return new ModelClient(policy, null, null, null, () -> System.nanoTime() / 1_000_000);
    }

    /** Worker-only. This session never reads the server policy, provider directory or usage file. */
    public static ModelClient local(UUID owner, String endpoint, String model, String secret, int limit) {
        return local(owner, endpoint, model, secret, limit, HttpClient::newBuilder,
                () -> System.nanoTime() / 1_000_000);
    }

    static ModelClient local(UUID owner, String endpoint, String model, String secret, int limit,
                             Supplier<HttpClient.Builder> builder, LongSupplier millis) {
        return local(owner, endpoint, model, secret, new Budget(limit), builder, millis);
    }

    /** Replacing credentials or a provider never creates a new world-session allowance. */
    public static ModelClient local(UUID owner, String endpoint, String model, String secret, Budget budget) {
        return local(owner, endpoint, model, secret, budget, HttpClient::newBuilder, () -> System.nanoTime() / 1_000_000);
    }

    public static ModelClient local(UUID owner, String endpoint, String model, String secret, int limit, Budget budget) {
        var client = local(owner, endpoint, model, secret, budget);
        try {
            client.limit(limit);
            return client;
        } catch (IllegalArgumentException invalid) {
            client.close();
            throw invalid;
        }
    }

    private static ModelClient local(UUID owner, String endpoint, String model, String secret, Budget budget,
                                     Supplier<HttpClient.Builder> builder, LongSupplier millis) {
        if (owner == null || owner.equals(new UUID(0, 0)) || AGENT == null || budget == null || !budget.local())
            throw new IllegalArgumentException();
        var provider = ProviderPair.temporary(endpoint, model, secret);
        var policy = new ProviderConfig.Policy(Set.of(owner), Set.of(owner), 1, 0, 512, 5000, 60000);
        return new ModelClient(policy, provider, http(builder, policy), budget, millis);
    }

    private static HttpClient http(Supplier<HttpClient.Builder> builder, ProviderConfig.Policy policy) {
        return builder.get().version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofMillis(policy.connectMs())).build();
    }

    /** Worker-only startup. Restart to adopt a new policy, endpoint or credential pair. */
    public static ModelClient open(Path policyFile, Path dataDir) {
        return open(policyFile, dataDir, () -> Path.of(System.getProperty("minebot.providerDir", "/etc/minebot")),
                HttpClient::newBuilder);
    }

    static ModelClient open(Path file, Path data, Supplier<Path> directory, Supplier<HttpClient.Builder> builder) {
        var policy = ProviderConfig.Policy.load(file);
        var budget = new Budget(data, policy.daily(), Clock.systemUTC());
        LongSupplier millis = () -> System.nanoTime() / 1_000_000;
        if (AGENT != null && !policy.players().isEmpty()) {
            try {
                var provider = ProviderConfig.load(directory.get());
                return new ModelClient(policy, provider, http(builder, policy), budget, millis);
            } catch (IOException | RuntimeException ignored) {
                // No fallback endpoint and no diagnostics containing administrator input.
            }
        }
        return new ModelClient(policy, null, null, budget, millis);
    }

    ModelClient(ProviderConfig.Policy policy, ProviderPair provider, HttpClient http,
                Budget budget, LongSupplier millis) {
        this(policy, provider, http, budget, millis, "");
    }

    private ModelClient(ProviderConfig.Policy policy, ProviderPair provider, HttpClient http,
                        Budget budget, LongSupplier millis, String previous) {
        this.previous = previous;
        this.policy = policy;
        this.provider = provider;
        this.contextKey = provider == null ? "" : endpointKey(provider);
        this.contextCapacity = provider == null ? 65536 : ContextBudget.declared(provider.model);
        this.http = http;
        this.budget = budget;
        this.millis = millis;
        status = provider == null ? "Not configured" : provider.verified ? SUCCESS : "Configured, unverified";
    }

    private static String endpointKey(ProviderPair provider) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(provider.endpoint().toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable.");
        }
    }

    @Override public String contextKey() { return contextKey; }
    @Override public int contextCapacity() { return contextCapacity; }
    @Override public boolean sensitive(String text) { return provider != null && provider.containsCredential(text); }

    /** Integrated setup only. Never contains a provider, client, or credential. */
    public record Settings(String endpoint, String model, int limit, int used, String previous, UUID revision) {}

    public Settings settings(UUID owner) {
        if (!allowed(owner) || !budget.local()) throw new IllegalArgumentException();
        return new Settings(provider.endpoint().toString(), provider.model, limit(), used(), previous, revision);
    }

    /** Validate on the server thread. Only the returned factory initializes HTTP on a worker. */
    public Supplier<ModelClient> replacement(UUID owner, Settings accepted, String endpoint, String model) {
        if (accepted == null || !settings(owner).revision().equals(accepted.revision()))
            throw new IllegalArgumentException();
        var next = provider.withModel(endpoint, model);
        var prior = provider.model.equals(model) ? previous : provider.model;
        var tls = http.sslContext();
        return () -> new ModelClient(policy, next, http(() -> HttpClient.newBuilder().sslContext(tls), policy),
                budget, millis, prior);
    }

    public Optional<String> status(UUID viewer) {
        return viewer != null && policy.administrators().contains(viewer) ? Optional.of(status) : Optional.empty();
    }

    public Optional<String> dedicatedStatus(UUID viewer, int intervalSeconds) {
        if (budget == null || budget.local()) return Optional.empty();
        return status(viewer).map(connection -> connection + " · Daily (UTC) · " + budget.today()
                .map(count -> "Used " + count.used() + " / " + budget.limit() + " · Remaining " + count.remaining())
                .orElse("Used unavailable · Remaining unavailable") + " · Interval " + intervalSeconds + "s");
    }

    public boolean allowed(UUID owner) {
        return !closed && provider != null && owner != null && policy.players().contains(owner);
    }

    public int noResponseTimeoutMs() { return policy.responseMs(); }
    public RunStats stats() { return stats; }

    public int remaining() { return closed || budget == null ? 0 : budget.remaining(); }
    public int used() { return budget == null ? 0 : budget.used(); }
    public int limit() { return budget == null ? 0 : budget.limit(); }
    public void limit(int value) {
        if (closed || budget == null) throw new IllegalArgumentException("Enable the model first.");
        budget.limit(value);
    }

    public record ProbeResult(boolean success, String reason) {}

    public CompletionStage<Boolean> testConnection(UUID owner) {
        return probe(owner, ProbeResult::success);
    }

    /** Only the outcome of this probe. Never expose provider contents or read the last global status. */
    public CompletionStage<ProbeResult> probe(UUID owner) {
        return probe(owner, Function.identity());
    }

    private synchronized <T> CompletionStage<T> probe(UUID owner, Function<ProbeResult, T> map) {
        if (!allowed(owner) || !budget.local())
            return CompletableFuture.completedFuture(map.apply(new ProbeResult(false, "Model test unavailable.")));
        var request = new Attempt(owner, UUID.randomUUID(), null);
        var attempt = enqueue(request);
        var probe = new CompletableFuture<T>();
        attempt.whenComplete((ignored, failure) -> {
            if (attempt.isCancelled()) probe.cancel(false);
            else if (failure == null) probe.complete(map.apply(new ProbeResult(true, "")));
            else probe.complete(map.apply(new ProbeResult(false, failure instanceof Failure rejected
                    ? reason(request, rejected) : "Connection failed")));
        });
        probe.whenComplete((ignored, failure) -> {
            if (probe.isCancelled()) attempt.cancel(true);
        });
        return probe;
    }

    /** One attempt only. Only the server knows whether a retry still has a live ticket. */
    public synchronized CompletionStage<String> submit(UUID owner, UUID requestId, IntentInput input) {
        if (closed) return CompletableFuture.failedFuture(new Failure(Kind.CLOSED));
        if (provider == null) return CompletableFuture.failedFuture(new Failure(Kind.DISABLED));
        if (!allowed(owner) || requestId == null || input == null || input.requiresClarification())
            return CompletableFuture.failedFuture(new Failure(Kind.DENIED));
        return enqueue(new Attempt(owner, requestId, input));
    }

    @Override public synchronized boolean available() {
        return !closed && (active.size() < policy.concurrent() || active.stream().anyMatch(attempt ->
                attempt.result.cancelled() && (attempt.next == null || attempt.next.result.cancelled())));
    }

    @Override public boolean exhausted() { return budget != null && budget.local() && remaining() == 0; }

    @Override public synchronized CompletableFuture<AgentDecision> decide(UUID owner, UUID request, WorldSummary summary) {
        if (!allowed(owner) || request == null || summary == null)
            return CompletableFuture.failedFuture(new Failure(Kind.DENIED));
        var attempt = new Attempt(owner, request, null, summary);
        var transfer = enqueue(attempt);
        var decoded = new CompletableFuture<AgentDecision>();
        transfer.whenComplete((ignored, failure) -> {
            if (transfer.isCancelled()) decoded.cancel(false);
            else if (failure != null) decoded.completeExceptionally(failure);
            else decoded.complete(attempt.decision);
        });
        decoded.whenComplete((ignored, failure) -> {
            if (decoded.isCancelled()) transfer.cancel(true);
        });
        return decoded;
    }

    private CompletableFuture<String> enqueue(Attempt attempt) {
        if (active.size() < policy.concurrent()) {
            stats.enqueue();
            start(attempt);
            return attempt.result;
        }
        // One immediate replacement may inherit a cancelling worker's slot, never an ordinary backlog.
        for (var running : active) {
            if (running.result.cancelled() && (running.next == null || running.next.result.cancelled())) {
                stats.enqueue();
                running.next = attempt;
                return attempt.result;
            }
        }
        return CompletableFuture.failedFuture(new Failure(Kind.BUSY));
    }

    private void start(Attempt attempt) {
        active.add(attempt);
        Thread.ofVirtual().name("minebot-model").start(attempt);
    }

    private static final class Result extends CompletableFuture<String> {
        private enum State { RESERVED, DISPATCHED, CANCELLED, FINISHED }
        private final RunStats stats;
        private volatile State state = State.RESERVED;
        Result(RunStats stats) { this.stats = stats; }
        boolean claim() {
            synchronized (stats) {
                if (state != State.RESERVED) return false;
                state = State.DISPATCHED;
                stats.dequeue(true);
                return true;
            }
        }
        boolean cancelled() { return state == State.CANCELLED; }
        void settle(RunStats.Result result) {
            synchronized (stats) {
                if (state == State.RESERVED) stats.dequeue(false);
                if (state == State.DISPATCHED) stats.transportEnded(result);
                if (!cancelled()) state = result == RunStats.Result.CANCELLED ? State.CANCELLED : State.FINISHED;
            }
        }
        @Override public boolean cancel(boolean interrupt) {
            settle(RunStats.Result.CANCELLED);
            return super.cancel(interrupt);
        }
    }

    private final class Attempt implements Runnable {
        final UUID owner, requestId;
        final IntentInput input;
        final WorldSummary summary;
        AgentDecision decision;
        final Result result = new Result(stats);
        final AtomicInteger statusCode = new AtomicInteger();
        final LimitedBody body = new LimitedBody(ChatReply.MAX_BYTES);
        final CompletableFuture<Void> errorHeaders = new CompletableFuture<>();
        Attempt next; // Guarded by ModelClient.this.
        CompletableFuture<HttpResponse<byte[]>> transport;
        long started;
        int window;
        OptionalInt reducedWindow = OptionalInt.empty();

        Attempt(UUID owner, UUID requestId, IntentInput input) {
            this(owner, requestId, input, null);
        }

        Attempt(UUID owner, UUID requestId, IntentInput input, WorldSummary summary) {
            this.owner = owner;
            this.requestId = requestId;
            this.input = input;
            this.summary = summary;
        }

        @Override public void run() {
            String reply = null;
            Failure failure = null;
            try {
                if (result.cancelled() || closed) return;
                window = summary == null ? contextCapacity : Math.min(summary.contextLimit(), contextCapacity);
                var request = request(input, summary, window);
                if (!budget.dispatch(owner, requestId, this::claim, () -> send(request))) throw new Failure(Kind.BUDGET);
                reply = await();
            } catch (Failure rejected) {
                failure = rejected;
            } catch (RuntimeException invalid) {
                failure = new Failure(Kind.RESPONSE);
            } finally {
                if (failure != null && !previous.isEmpty() && statusCode.get() != 0) {
                    failure = new Failure(failure.kind(), failure.explanation()
                            + " To switch back, use /minebot config model setup and select Previous model.");
                }
                if (transport != null) transport.cancel(true);
                finish(this, failure);
            }
            if (result.cancelled() || closed) result.cancel(true);
            else if (failure == null) result.complete(reply);
            else result.completeExceptionally(failure);
        }

        private boolean claim() {
            started = millis.getAsLong();
            // Linearize dispatch against both cancel and close. Never hold this lock over HTTP or disk.
            synchronized (ModelClient.this) {
                return !closed && result.claim();
            }
        }

        private void send(HttpRequest request) {
            transport = http.<byte[]>sendAsync(request, info -> {
                statusCode.set(info.statusCode());
                if (info.statusCode() == 200) return body;
                if (summary != null && (info.statusCode() == 400 || info.statusCode() == 422)) {
                    errorHeaders.complete(null);
                    return new LimitedBody(ERROR_BYTES);
                }
                return HttpResponse.BodySubscribers.mapping(HttpResponse.BodySubscribers.ofInputStream(), stream -> {
                    try { stream.close(); } catch (IOException ignored) {}
                    return new byte[0];
                });
            });
        }

        /** Wake on cancellation without interrupting a file write. Only this virtual worker ever waits. */
        private String await() {
            try {
                long remaining = policy.responseMs() - (millis.getAsLong() - started);
                CompletableFuture.anyOf(transport, result, errorHeaders).get(remaining, TimeUnit.MILLISECONDS);
                // An error response cannot occupy a worker for the full successful-answer timeout.
                if (errorHeaders.isDone() && !transport.isDone()) {
                    remaining = policy.responseMs() - (millis.getAsLong() - started);
                    CompletableFuture.anyOf(transport, result).get(Math.min(remaining, ERROR_WAIT_MS), TimeUnit.MILLISECONDS);
                }
                var response = transport.getNow(null);
                if (response == null) throw new Failure(Kind.CLOSED);
                if (summary != null && response.statusCode() == 413)
                    reducedWindow = OptionalInt.of(Math.max(MIN_WINDOW, window / 2));
                else if (errorHeaders.isDone())
                    reducedWindow = reducedContextWindow(response.body(), window);
                if (reducedWindow.isPresent())
                    throw new Failure(Kind.CAPACITY, "Provider rejected the context size. No automatic retry.");
                if (response.statusCode() != 200) throw httpError(response.statusCode());
                var text = decode(response.body());
                if (summary != null) {
                    decision = new PlanCodec().decision(text, summary.actors().keySet());
                    if (provider.containsCredential(decision.message())) throw new Failure(Kind.RESPONSE);
                    if (!decision.message().isEmpty()) IntentInput.talk(decision.message());
                } else if (input == null && new PlanCodec().decision(text, Set.of()).kind() != AgentDecision.Kind.REPLY)
                    throw new Failure(Kind.RESPONSE);
                return text;
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                throw new Failure(Kind.CLOSED);
            } catch (TimeoutException | ExecutionException ex) {
                int code = statusCode.get();
                if (code != 0 && code != 200) throw httpError(code);
                if (body.oversized) throw new Failure(Kind.RESPONSE);
                if (ex instanceof TimeoutException || ex.getCause() instanceof HttpTimeoutException)
                    throw new Failure(Kind.TIMEOUT);
                if (code == 0 && ex.getCause() instanceof java.net.ConnectException)
                    throw new Failure(Kind.CONNECTION);
                if (ex.getCause() instanceof IOException && !(ex.getCause() instanceof SSLException))
                    throw new Failure(Kind.CONNECTION, "Provider disconnected. Request may have been charged.");
                throw new Failure(Kind.RESPONSE);
            }
        }
    }

    private synchronized void finish(Attempt attempt, Failure failure) {
        active.remove(attempt);
        attempt.result.settle(closed ? RunStats.Result.CANCELLED : failure == null ? RunStats.Result.SUCCESS
                : failure.kind() == Kind.TIMEOUT ? RunStats.Result.TIMEOUT : RunStats.Result.FAILED);
        if (closed) return;
        if (attempt.next != null && !attempt.next.result.cancelled()) start(attempt.next);
        if (attempt.result.cancelled()) return;
        // Ignore feedback for a larger window superseded by another completed request.
        if (attempt.window <= contextCapacity && attempt.reducedWindow.isPresent())
            contextCapacity = Math.min(contextCapacity, attempt.reducedWindow.getAsInt());
        if (failure == null) status = SUCCESS;
        else if (failure.kind() != Kind.BUDGET) status = reason(attempt, failure);
    }

    private static String reason(Attempt attempt, Failure failure) {
        if (attempt.input == null && !failure.detail.isEmpty()) return failure.explanation();
        return switch (failure.kind()) {
            case CAPACITY -> failure.explanation();
            case AUTHENTICATION -> "Authentication failed";
            case RATE_LIMITED -> "Rate limited";
            case RESPONSE -> attempt.input == null && attempt.statusCode.get() == 200
                    ? "Invalid response format" : "Connection failed";
            case BUSY -> "Model busy. Try again shortly.";
            case BUDGET -> "No requests left.";
            default -> "Connection failed";
        };
    }

    private HttpRequest request(IntentInput input, WorldSummary summary, int window) {
        var messages = new JsonArray();
        if (summary != null) {
            if (provider.containsCredential(summary.goal()) || provider.containsCredential(summary.question())
                    || summary.corrections().stream().anyMatch(provider::containsCredential)
                    || summary.notes().stream().anyMatch(provider::containsCredential)
                    || summary.history().stream().anyMatch(turn -> provider.containsCredential(turn.player())
                            || provider.containsCredential(turn.answer()))
                    || summary.actors().values().stream().anyMatch(role -> provider.containsCredential(role.activeGoal())))
                throw new Failure(Kind.DENIED);
            var json = ContextBudget.fit(AGENT, summary, window, policy.tokens());
            messages.add(message("system", AGENT));
            messages.add(message("user", json));
        } else if (input == null) {
            messages.add(message("user", "Return only this JSON: {\"decision\":\"reply\",\"message\":\"OK\"}"));
        } else {
            if (provider.containsCredential(input.modelMessage())) throw new Failure(Kind.DENIED);
            messages.add(message("system", INSTRUCTIONS + String.join(", ", input.roles().keySet())));
            messages.add(message("user", input.modelMessage()));
        }
        var body = ProviderPair.chatBody(provider.endpoint(), provider.model,
                input == null && summary == null ? 32 : policy.tokens());
        body.add("messages", messages);
        byte[] wire = body.toString().getBytes(StandardCharsets.UTF_8);
        if (wire.length > 512 * 1024) throw new Failure(Kind.CAPACITY);
        return provider.request().timeout(Duration.ofMillis(policy.responseMs()))
                .POST(HttpRequest.BodyPublishers.ofByteArray(wire)).build();
    }

    private static JsonObject message(String role, String content) {
        var message = new JsonObject();
        message.addProperty("role", role);
        message.addProperty("content", content);
        return message;
    }

    // BodyHandlers.limiting reports IOException for both overflow and a broken stream.
    // Mark overflow explicitly so only a genuine disconnect can qualify for a retry.
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> bytes = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription upstream;
        private int remaining;
        private volatile boolean oversized;

        LimitedBody(int limit) { remaining = limit; }

        @Override public CompletionStage<byte[]> getBody() { return bytes.getBody(); }
        @Override public void onSubscribe(Flow.Subscription subscription) {
            upstream = subscription;
            bytes.onSubscribe(subscription);
        }
        @Override public void onNext(List<ByteBuffer> buffers) {
            if (oversized) return;
            for (var buffer : buffers) {
                if (buffer.remaining() > remaining) {
                    oversized = true;
                    bytes.onError(new Failure(Kind.RESPONSE));
                    upstream.cancel();
                    return;
                }
                remaining -= buffer.remaining();
            }
            bytes.onNext(buffers);
        }
        @Override public void onError(Throwable failure) { if (!oversized) bytes.onError(failure); }
        @Override public void onComplete() { if (!oversized) bytes.onComplete(); }
    }

    /** Only a bounded, complete context rejection may teach a smaller window. Keep no provider text. */
    private static OptionalInt reducedContextWindow(byte[] bytes, int attempted) {
        if (bytes.length == 0 || bytes.length > ERROR_BYTES) return OptionalInt.empty();
        try {
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            var doc = StrictJson.readObject(new StringReader(json));
            if (!(doc.get("error") instanceof JsonObject error)) return OptionalInt.empty();
            var fallback = OptionalInt.of(Math.max(MIN_WINDOW, attempted / 2));
            boolean overflow = false;
            for (String key : List.of("code", "type")) {
                if (error.get(key) instanceof JsonPrimitive code && code.isString()
                        && Set.of("context_length_exceeded", "context_window_exceeded", "max_context_length_exceeded",
                                "context_too_long", "input_too_long").contains(code.getAsString().toLowerCase(Locale.ROOT)))
                    overflow = true;
            }
            if (!(error.get("message") instanceof JsonPrimitive message) || !message.isString())
                return overflow ? fallback : OptionalInt.empty();
            String text = message.getAsString().toLowerCase(Locale.ROOT);
            var window = REPORTED_WINDOW.matcher(text);
            while (window.find()) {
                long limit = Long.parseLong(window.group("limit").replace(",", ""));
                String requested = window.group("requested");
                if (requested != null && Long.parseLong(requested.replace(",", "")) <= limit) continue;
                return limit >= MIN_WINDOW && limit < attempted ? OptionalInt.of((int) limit) : fallback;
            }
            overflow |= text.contains("exceeds the context window")
                    || text.contains("context length exceeded") || text.contains("context window exceeded");
            return overflow ? fallback : OptionalInt.empty();
        } catch (IOException | RuntimeException invalid) {
            return OptionalInt.empty();
        }
    }

    private static Failure httpError(int code) {
        if (code == 400) return new Failure(Kind.RESPONSE, "HTTP 400: Check model and request parameters.");
        if (code == 404) return new Failure(Kind.RESPONSE, "HTTP 404: Check endpoint path and model ID.");
        if (code == 403) return new Failure(Kind.AUTHENTICATION, "HTTP 403: Check model access permissions.");
        return new Failure(switch (code) {
            case 401 -> Kind.AUTHENTICATION;
            case 429 -> Kind.RATE_LIMITED;
            case 408, 500, 502, 503, 504 -> Kind.TEMPORARY;
            default -> Kind.RESPONSE;
        });
    }

    /** The returned content is untrusted plan data. PlanCodec still checks all role and action permissions. */
    private static String decode(byte[] body) {
        try {
            return ChatReply.content(body);
        } catch (ChatReply.Truncated truncated) {
            throw new Failure(Kind.RESPONSE, "Output length limit reached. Request a shorter plan.");
        } catch (ChatReply.Empty empty) {
            throw new Failure(Kind.RESPONSE, "Empty response content.");
        } catch (IOException | RuntimeException malformed) {
            throw new Failure(Kind.RESPONSE);
        }
    }

    @Override public void close() {
        var pending = new ArrayList<Result>();
        synchronized (this) {
            if (closed) return;
            closed = true;
            for (var attempt : active) {
                pending.add(attempt.result);
                if (attempt.next != null) pending.add(attempt.next.result);
            }
        }
        for (var result : pending) result.cancel(true);
        if (http != null) Thread.startVirtualThread(http::shutdownNow);
    }
}
