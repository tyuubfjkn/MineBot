package dev.minebot.bot;

import dev.minebot.bot.SessionManager.OwnerState;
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
    private OwnerState state = OwnerState.ACTIVE;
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
        if (session != owner) return;
        if (state != OwnerState.ACTIVE) {
            state = OwnerState.DEAD;
            return;
        }
        if (active == null || !retained.test(owner)) {
            disable();
            return;
        }
        state = OwnerState.DEAD;
        cancelProbe();
        retire.run();
    }

    /** The server verified continuity. Only tick() may restore access to the provider. */
    void replace(S previous, S current) {
        if (state == OwnerState.ACTIVE || session != previous) return;
        session = current;
        state = OwnerState.REPLACED;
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
        state = OwnerState.ACTIVE;
        // Do not cancel the future. A client created during cancellation still needs closing.
        if (opening != null) opening.thenAccept(ModelClient::close);
        opening = null;
        if (active != null) active.close();
        active = null;
        cancelProbe();
        retire.run();
    }

    ModelClient client() {
        return state == OwnerState.ACTIVE && active != null && valid.test(session) ? active : fallback;
    }

    String status(UUID owner) {
        // A panel poll may precede the first tick after vanilla updates listener.player.
        if (state != OwnerState.ACTIVE) return "Off";
        tick();
        if (opening != null) return "Starting";
        if (active == null) return "Off";
        return "Enabled · " + active.remaining() + " left · "
                + (probe == null ? active.status(owner).orElse("") : "Testing");
    }

    void test(S caller, UUID owner) {
        if (state == OwnerState.ACTIVE) tick();
        if (state != OwnerState.ACTIVE || session != caller || active == null || !active.allowed(owner))
            throw new IllegalArgumentException("Enable the model first.");
        if (probe != null) throw new IllegalArgumentException("A test is already in progress.");
        if (active.remaining() == 0) throw new IllegalArgumentException("No requests left.");
        probe = active.probe(owner).toCompletableFuture();
    }

    void tick() {
        if (session == null) return;
        if (state != OwnerState.ACTIVE) {
            if (!retained.test(session)) disable();
            else if (state == OwnerState.REPLACED && valid.test(session)) state = OwnerState.ACTIVE;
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
