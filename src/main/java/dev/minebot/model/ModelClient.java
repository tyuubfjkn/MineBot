package dev.minebot.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.minebot.bot.ProfileStore;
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
        private Failure(Kind kind) {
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
    private final Set<CompletableFuture<String>> active = new HashSet<>();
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

    private ModelClient(ProviderConfig.Policy policy, ProviderConfig provider, HttpClient http,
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

    /** One attempt only. Only the server knows whether a retry still has a live ticket. */
    public synchronized CompletionStage<String> submit(UUID owner, UUID requestId, IntentInput input) {
        if (closed) return CompletableFuture.failedFuture(new Failure(Kind.CLOSED));
        if (provider == null) return CompletableFuture.failedFuture(new Failure(Kind.DISABLED));
        if (!allowed(owner) || requestId == null || input == null || input.requiresClarification())
            return CompletableFuture.failedFuture(new Failure(Kind.DENIED));
        if (active.size() >= policy.concurrent()) return CompletableFuture.failedFuture(new Failure(Kind.BUSY));

        var result = new CompletableFuture<String>();
        active.add(result);
        var worker = Thread.ofVirtual().name("minebot-model").unstarted(() -> attempt(owner, requestId, input, result));
        result.whenComplete((reply, error) -> {
            if (result.isCancelled()) {
                synchronized (this) { active.remove(result); }
                Thread.startVirtualThread(worker::interrupt);
            }
        });
        worker.start();
        return result;
    }

    private void attempt(UUID owner, UUID requestId, IntentInput input, CompletableFuture<String> result) {
        String reply = null;
        Failure failure = null;
        try {
            var request = request(input);
            if (result.isCancelled() || closed) return;
            if (!budget.tryAcquire(owner, requestId)) throw new Failure(Kind.BUDGET);
            if (result.isCancelled() || closed) return;
            reply = exchange(request);
        } catch (Failure rejected) {
            failure = rejected;
        } catch (RuntimeException invalid) {
            failure = new Failure(Kind.RESPONSE);
        }
        synchronized (this) {
            if (closed || !active.remove(result) || result.isCancelled()) return;
            status = failure == null ? SUCCESS : switch (failure.kind()) {
                case AUTHENTICATION -> "Authentication failed";
                case RATE_LIMITED -> "Rate limited";
                case BUDGET -> status;
                default -> "Connection failed";
            };
        }
        if (failure == null) result.complete(reply);
        else result.completeExceptionally(failure);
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

    /** Bound the entire attempt including stalled bodies. Only this request's virtual thread waits. */
    private String exchange(HttpRequest request) {
        var statusCode = new AtomicInteger();
        var body = new LimitedBody();
        long start = millis.getAsLong();
        var future = http.<byte[]>sendAsync(request, info -> {
            statusCode.set(info.statusCode());
            if (info.statusCode() == 200) return body;
            return HttpResponse.BodySubscribers.mapping(HttpResponse.BodySubscribers.ofInputStream(), stream -> {
                try { stream.close(); } catch (IOException ignored) {}
                return new byte[0];
            });
        });
        try {
            long remaining = policy.responseMs() - (millis.getAsLong() - start);
            var response = future.get(remaining, TimeUnit.MILLISECONDS);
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
        } finally {
            future.cancel(true);
        }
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
        List<CompletableFuture<String>> pending;
        synchronized (this) {
            if (closed) return;
            closed = true;
            pending = List.copyOf(active);
        }
        for (var result : pending) result.cancel(true);
        if (http != null) Thread.startVirtualThread(http::shutdownNow);
    }
}
