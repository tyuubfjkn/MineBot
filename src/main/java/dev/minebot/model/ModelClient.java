package dev.minebot.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.minebot.bot.ProfileStore;
import dev.minebot.metrics.RunStats;
import java.io.IOException;
import java.io.StringReader;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import javax.net.ssl.SSLException;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One startup snapshot and one reusable HTTP client per server. Never accepts live game objects. */
public final class ModelClient implements AutoCloseable {
    public enum Kind {
        DISABLED, DENIED, BUSY, BUDGET, CLOSED, AUTHENTICATION, RATE_LIMITED, RESPONSE,
        CONNECTION, TIMEOUT, TEMPORARY
    }

    /** No URL, response body, headers or underlying exception may cross this boundary. */
    public static final class Failure extends RuntimeException {
        private final Kind kind;
        Failure(Kind kind) {
            super(kind.name(), null, false, false);
            this.kind = kind;
        }
        public Kind kind() { return kind; }
        public boolean retryable() {
            return kind == Kind.CONNECTION || kind == Kind.TIMEOUT || kind == Kind.TEMPORARY;
        }
    }

    private static final String INSTRUCTIONS = """
            Translate the user order into JSON only. Return {"plans":{"b1":[{"action":"follow","target":"owner","count":0}]}}
            with one array of 1-3 ordered steps for EACH supplied role. Only include action, target, count.
            For owner use follow, retreat, return_to_owner or deliver. For self use stop, wait, explain (questions)
            or clarify (unclear or unsupported). Count is 0 except for target pointed with action mine_iron
            (1-8 blocks) or bridge_preview (1-5 blocks). Never invent orders, quantities, coordinates or commands.
            Roles in order:\s""";
    private static final String SUCCESS = "Last request succeeded";
    private final ProviderConfig.Policy policy;
    private final ProviderConfig provider;
    private final HttpClient http;
    private final Budget budget;
    private final LongSupplier millis;
    private final RunStats stats = new RunStats();
    private final Set<Attempt> active = new HashSet<>();
    private volatile String status;
    private volatile boolean closed;

    /** Worker-only startup. Restart to adopt a new policy, endpoint or credential pair. */
    public static ModelClient open(Path policyFile, Path dataDir) {
        return open(policyFile, dataDir, () -> Path.of(System.getProperty("minebot.providerDir", "/etc/minebot")),
                HttpClient::newBuilder);
    }

    static ModelClient open(Path file, Path data, Supplier<Path> directory, Supplier<HttpClient.Builder> builder) {
        var policy = ProviderConfig.Policy.load(file);
        var budget = new Budget(data, policy.daily(), Clock.systemUTC());
        LongSupplier millis = () -> System.nanoTime() / 1_000_000;
        if (!policy.players().isEmpty()) {
            try {
                var provider = ProviderConfig.load(directory.get());
                var http = builder.get().version(HttpClient.Version.HTTP_1_1)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .connectTimeout(Duration.ofMillis(policy.connectMs())).build();
                return new ModelClient(policy, provider, http, budget, millis);
            } catch (IOException | RuntimeException ignored) {
                // No fallback endpoint and no diagnostics containing administrator input.
            }
        }
        return new ModelClient(policy, null, null, budget, millis);
    }

    ModelClient(ProviderConfig.Policy policy, ProviderConfig provider, HttpClient http,
                Budget budget, LongSupplier millis) {
        this.policy = policy;
        this.provider = provider;
        this.http = http;
        this.budget = budget;
        this.millis = millis;
        status = provider == null ? "Not configured" : provider.verified ? SUCCESS : "Configured, unverified";
    }

    public Optional<String> status(UUID viewer) {
        return viewer != null && policy.administrators().contains(viewer) ? Optional.of(status) : Optional.empty();
    }

    public boolean allowed(UUID owner) {
        return !closed && provider != null && owner != null && policy.players().contains(owner);
    }

    public int noResponseTimeoutMs() { return policy.responseMs(); }
    public RunStats stats() { return stats; }

    /** One attempt only. Only the server knows whether a retry still has a live ticket. */
    public synchronized CompletionStage<String> submit(UUID owner, UUID requestId, IntentInput input) {
        if (closed) return CompletableFuture.failedFuture(new Failure(Kind.CLOSED));
        if (provider == null) return CompletableFuture.failedFuture(new Failure(Kind.DISABLED));
        if (!allowed(owner) || requestId == null || input == null || input.requiresClarification())
            return CompletableFuture.failedFuture(new Failure(Kind.DENIED));
        var attempt = new Attempt(owner, requestId, input);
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
        final Result result = new Result(stats);
        final AtomicInteger statusCode = new AtomicInteger();
        final LimitedBody body = new LimitedBody();
        Attempt next; // Guarded by ModelClient.this.
        CompletableFuture<HttpResponse<byte[]>> transport;
        long started;

        Attempt(UUID owner, UUID requestId, IntentInput input) {
            this.owner = owner;
            this.requestId = requestId;
            this.input = input;
        }

        @Override public void run() {
            String reply = null;
            Failure failure = null;
            try {
                if (result.cancelled() || closed) return;
                var request = request(input);
                if (!budget.tryAcquire(owner, requestId, () -> dispatch(request))) throw new Failure(Kind.BUDGET);
                reply = await();
            } catch (Failure rejected) {
                failure = rejected;
            } catch (RuntimeException invalid) {
                failure = new Failure(Kind.RESPONSE);
            } finally {
                if (transport != null) transport.cancel(true);
                finish(this, failure);
            }
            if (result.cancelled() || closed) result.cancel(true);
            else if (failure == null) result.complete(reply);
            else result.completeExceptionally(failure);
        }

        private boolean dispatch(HttpRequest request) {
            started = millis.getAsLong();
            // Linearize dispatch against both cancel and close. Never hold this lock over HTTP or disk.
            synchronized (ModelClient.this) {
                if (closed || !result.claim()) return false;
            }
            transport = http.<byte[]>sendAsync(request, info -> {
                statusCode.set(info.statusCode());
                if (info.statusCode() == 200) return body;
                return HttpResponse.BodySubscribers.mapping(HttpResponse.BodySubscribers.ofInputStream(), stream -> {
                    try { stream.close(); } catch (IOException ignored) {}
                    return new byte[0];
                });
            });
            return true;
        }

        /** Wake on cancellation without interrupting a file write. Only this virtual worker ever waits. */
        private String await() {
            try {
                long remaining = policy.responseMs() - (millis.getAsLong() - started);
                CompletableFuture.anyOf(transport, result).get(remaining, TimeUnit.MILLISECONDS);
                var response = transport.getNow(null);
                if (response == null) throw new Failure(Kind.CLOSED);
                if (response.statusCode() != 200) throw httpError(response.statusCode());
                return decode(response.body());
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
                throw new Failure(Kind.CLOSED);
            } catch (TimeoutException | ExecutionException ex) {
                int code = statusCode.get();
                if (code != 0 && code != 200) throw httpError(code);
                if (body.oversized) throw new Failure(Kind.RESPONSE);
                if (ex instanceof TimeoutException || ex.getCause() instanceof HttpTimeoutException)
                    throw new Failure(Kind.TIMEOUT);
                if (ex.getCause() instanceof IOException && !(ex.getCause() instanceof SSLException))
                    throw new Failure(Kind.CONNECTION);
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
        status = failure == null ? SUCCESS : switch (failure.kind()) {
            case AUTHENTICATION -> "Authentication failed";
            case RATE_LIMITED -> "Rate limited";
            case BUDGET -> status;
            default -> "Connection failed";
        };
    }

    private HttpRequest request(IntentInput input) {
        var messages = new JsonArray();
        messages.add(message("system", INSTRUCTIONS + String.join(", ", input.roles().keySet())));
        messages.add(message("user", input.modelMessage()));
        var body = new JsonObject();
        body.addProperty("model", provider.model);
        body.addProperty("max_tokens", policy.tokens());
        body.add("messages", messages);
        return provider.request().timeout(Duration.ofMillis(policy.responseMs()))
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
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
        private int remaining = 65536;
        private volatile boolean oversized;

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

    private static Failure httpError(int code) {
        return new Failure(switch (code) {
            case 401, 403 -> Kind.AUTHENTICATION;
            case 429 -> Kind.RATE_LIMITED;
            case 408, 500, 502, 503, 504 -> Kind.TEMPORARY;
            default -> Kind.RESPONSE;
        });
    }

    /** The returned content is untrusted plan data. PlanCodec still checks all role and action permissions. */
    private static String decode(byte[] body) {
        try {
            var text = UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
            var doc = ProfileStore.readObject(new StringReader(text));
            if (doc.has("error") && !doc.get("error").isJsonNull()) throw new Failure(Kind.RESPONSE);
            var choice = doc.getAsJsonArray("choices").get(0).getAsJsonObject();
            if (choice.has("finish_reason") && !"stop".equals(choice.get("finish_reason").getAsString()))
                throw new Failure(Kind.RESPONSE);
            var content = choice.getAsJsonObject("message").getAsJsonPrimitive("content");
            if (!content.isString() || content.getAsString().isBlank()) throw new Failure(Kind.RESPONSE);
            return content.getAsString();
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
