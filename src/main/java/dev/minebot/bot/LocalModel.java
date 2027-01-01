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
    private final Predicate<S> retained;
    private final BiConsumer<S, String> send;
    private final Runnable retire;
    private S session;
    private boolean paused;
    private ModelClient active;
    private CompletableFuture<ModelClient> opening;
    private CompletableFuture<ModelClient.ProbeResult> probe;

    LocalModel(ModelClient fallback, Predicate<S> valid, Predicate<S> retained, BiConsumer<S, String> send, Runnable retire) {
        this.fallback = fallback;
        this.valid = valid;
        this.retained = retained;
        this.send = send;
        this.retire = retire;
    }

    /** An installed provider can wait for this connection only. Never finish setup across death. */
    void pause(S owner) {
        if (session != owner || paused) return;
        if (active == null || !retained.test(owner)) {
            disable();
            return;
        }
        paused = true;
        cancelProbe();
        retire.run();
    }

    void resume(S previous, S current) {
        if (!paused || session != previous || !valid.test(current)) return;
        session = current;
        paused = false;
    }

    private void cancelProbe() {
        if (probe != null) probe.cancel(true);
        probe = null;
    }

    void enable(S owner, CompletableFuture<ModelClient> client) {
        disable();
        session = owner;
        opening = client;
    }

    void disable() {
        if (session == null) return;
        session = null;
        paused = false;
        // Do not cancel the future. A client created during cancellation still needs closing.
        if (opening != null) opening.thenAccept(ModelClient::close);
        opening = null;
        if (active != null) active.close();
        active = null;
        cancelProbe();
        retire.run();
    }

    ModelClient client() {
        return !paused && active != null && valid.test(session) ? active : fallback;
    }

    String status(UUID owner) {
        // A panel poll may precede the first tick after vanilla updates listener.player.
        if (paused) return "Off";
        tick();
        if (opening != null) return "Starting";
        if (active == null) return "Off";
        return "Enabled · " + active.remaining() + " left · "
                + (probe == null ? active.status(owner).orElse("") : "Testing");
    }

    void test(S caller, UUID owner) {
        if (!paused) tick();
        if (paused || session != caller || active == null || !active.allowed(owner))
            throw new IllegalArgumentException("Enable the model first.");
        if (probe != null) throw new IllegalArgumentException("A test is already in progress.");
        if (active.remaining() == 0) throw new IllegalArgumentException("No requests left.");
        probe = active.probe(owner).toCompletableFuture();
    }

    void tick() {
        if (session == null) return;
        if (paused) {
            if (!retained.test(session)) disable();
            return;
        }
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
            var result = probe.isCompletedExceptionally()
                    ? new ModelClient.ProbeResult(false, "Check settings and allowance.") : probe.resultNow();
            probe = null;
            send.accept(session, result.success() ? "Model test succeeded." : "Model test failed. " + result.reason());
        }
    }
}
