package dev.minebot.bot;

import dev.minebot.model.ModelClient;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/** Server-thread mailbox. A worker can finish late but can never install its own client. */
final class LocalModel<S> {
    private final ModelClient fallback;
    private final Predicate<S> valid;
    private final BiConsumer<S, String> send;
    private final Runnable retire;
    private S session;
    private ModelClient active;
    private CompletableFuture<ModelClient> opening;
    private CompletableFuture<Boolean> probe;
    private UUID probing;

    LocalModel(ModelClient fallback, Predicate<S> valid, BiConsumer<S, String> send, Runnable retire) {
        this.fallback = fallback;
        this.valid = valid;
        this.send = send;
        this.retire = retire;
    }

    void enable(S owner, CompletableFuture<ModelClient> client) {
        disable();
        session = owner;
        opening = client;
    }

    void disable() {
        if (session == null) return;
        session = null;
        // Do not cancel the future. A client created during cancellation still needs closing.
        if (opening != null) opening.thenAccept(ModelClient::close);
        opening = null;
        if (active != null) active.close();
        active = null;
        probe = null;
        retire.run();
    }

    ModelClient client() {
        return active != null && valid.test(session) ? active : fallback;
    }

    String status(UUID owner) {
        tick();
        if (opening != null) return "Starting";
        if (active == null) return "Off";
        return "Enabled · " + active.remaining() + " left · "
                + (probe == null ? active.status(owner).orElse("") : "Testing");
    }

    void test(S caller, UUID owner) {
        tick();
        if (session != caller || active == null || !active.allowed(owner))
            throw new IllegalArgumentException("Enable the model first.");
        if (probe != null) throw new IllegalArgumentException("A test is already in progress.");
        if (active.remaining() == 0) throw new IllegalArgumentException("No requests left.");
        probing = owner;
        probe = active.testConnection(owner).toCompletableFuture();
    }

    void tick() {
        if (session == null) return;
        if (!valid.test(session)) {
            disable();
            return;
        }
        if (opening != null && opening.isDone()) {
            var result = opening;
            opening = null;
            if (result.isCompletedExceptionally()) {
                var recipient = session;
                session = null;
                send.accept(recipient, "Model unavailable. Check the HTTPS endpoint, model, key and limit.");
            } else {
                active = result.resultNow();
                send.accept(session, "Model enabled for this session. " + active.remaining() + " requests left.");
            }
        }
        if (probe != null && probe.isDone()) {
            boolean ok = !probe.isCompletedExceptionally() && probe.resultNow();
            probe = null;
            send.accept(session, ok ? "Model test succeeded." : "Model test failed. "
                    + active.status(probing).orElse("Check settings and allowance."));
        }
    }
}
