package dev.minebot.bot;

import dev.minebot.bot.SessionManager.OwnerState;
import dev.minebot.model.Budget;
import dev.minebot.model.ModelClient;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/** Server-thread mailbox. A worker can finish late but can never install its own client. */
final class LocalModel<S> {
    private final ModelClient fallback;
    private final Predicate<S> valid;
    private final Predicate<S> retained;
    private final BiConsumer<S, String> send;
    private final BiConsumer<ModelClient, ModelClient> retire;
    private S session;
    private OwnerState state = OwnerState.ACTIVE;
    private ModelClient active;
    private CompletableFuture<ModelClient> opening;
    private int requestedLimit;
    private CompletableFuture<ModelClient.ProbeResult> probe;

    LocalModel(ModelClient fallback, Predicate<S> valid, Predicate<S> retained, BiConsumer<S, String> send,
               BiConsumer<ModelClient, ModelClient> retire) {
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
        discardOpening();
        cancelProbe();
        retire.accept(active, active);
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

    ModelClient.Settings settings(S owner, UUID id, Budget budget) {
        if (!valid.test(owner) || session != null && (owner != session || state != OwnerState.ACTIVE))
            throw new IllegalArgumentException();
        return active == null ? new ModelClient.Settings("", "", budget.limit(), budget.used(), "", null)
                : active.settings(id);
    }

    void configure(S owner, UUID id, String endpoint, String model, String key, int limit,
                   ModelClient.Settings reuse, Budget budget, Executor worker) {
        settings(owner, id, budget);
        if (limit < 1 || limit > 1000 || key == null || opening != null) throw new IllegalArgumentException();
        if (reuse != null) {
            if (active == null || !key.isEmpty()) throw new IllegalArgumentException();
            enable(owner, CompletableFuture.supplyAsync(active.replacement(id, reuse, endpoint, model), worker));
        } else {
            if (key.isEmpty()) throw new IllegalArgumentException();
            enable(owner, CompletableFuture.supplyAsync(() -> ModelClient.local(id, endpoint, model, key, budget), worker));
        }
        requestedLimit = limit;
    }

    void enable(S owner, CompletableFuture<ModelClient> client) {
        if (session != null && owner != session) disable();
        discardOpening();
        session = owner;
        opening = client;
    }

    private void discardOpening() {
        // Do not cancel the future. A client created during cancellation still needs closing.
        if (opening != null) opening.thenAccept(ModelClient::close);
        opening = null;
        requestedLimit = 0;
    }

    void disable() {
        if (session == null) return;
        session = null;
        state = OwnerState.ACTIVE;
        discardOpening();
        var old = active;
        if (old != null) old.close();
        active = null;
        cancelProbe();
        retire.accept(old, null);
    }

    ModelClient client() {
        return state == OwnerState.ACTIVE && active != null && valid.test(session) ? active : fallback;
    }

    String status(UUID owner) {
        // A panel poll may precede the first tick after vanilla updates listener.player.
        if (state != OwnerState.ACTIVE) return "Off";
        tick();
        if (opening != null && active == null) return "Starting";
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
                if (active == null) session = null;
                send.accept(recipient, "Model setup failed. Check the HTTPS endpoint, model, key and limit."
                        + (active == null ? "" : " Previous model still enabled."));
            } else {
                if (active != null) {
                    cancelProbe();
                    retire.accept(active, result.resultNow());
                    active.close();
                }
                active = result.resultNow();
                if (requestedLimit != 0) active.limit(requestedLimit);
                send.accept(session, "Model enabled for this session. " + active.remaining() + " requests left.");
            }
            requestedLimit = 0;
        }
        if (probe != null && probe.isDone()) {
            var result = probe.isCompletedExceptionally()
                    ? new ModelClient.ProbeResult(false, "Check settings and allowance.") : probe.resultNow();
            probe = null;
            send.accept(session, result.success() ? "Model test succeeded." : "Model test failed. " + result.reason());
        }
    }
}
