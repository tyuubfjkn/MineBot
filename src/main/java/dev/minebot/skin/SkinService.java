package dev.minebot.skin;

import com.mojang.authlib.GameProfileRepository;
import com.mojang.authlib.SignatureState;
import com.mojang.authlib.minecraft.SessionService;
import com.mojang.authlib.properties.Property;
import dev.minebot.bot.BotId;
import dev.minebot.bot.ProfileStore;
import dev.minebot.bot.ProfileStore.Texture;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Game-thread selection and cache. Workers handle only authlib and immutable source data. */
public final class SkinService implements AutoCloseable {
    private record Request(String name, CompletableFuture<Boolean> result) {}
    private static final class Check {
        final Texture source;
        final CompletableFuture<Optional<Property>> result = new CompletableFuture<>();
        final boolean saving;
        long retryAt = Long.MAX_VALUE;

        Check(Texture source, boolean saving) {
            this.source = source;
            this.saving = saving;
        }
    }

    private final Thread thread = Thread.currentThread();
    private final ProfileStore profiles;
    private final SkinCatalog catalog;
    private final Function<BotId, ?> onlineSession;
    private final Function<BotId, ?> receiptSession;
    private final Executor game;
    private final GameProfileRepository repository;
    private final SessionService sessionService;
    private final LongSupplier millis;
    private final Map<BotId, Request> pending = new HashMap<>();
    private final Map<BotId, Check> checked = new HashMap<>();
    private final Set<BotId> failed = new HashSet<>();
    // Hung lookups cannot consume the cache verifier, the game executor or the profile writer.
    private final ExecutorService lookups = pool("lookup", 2);
    private final ExecutorService verifier = pool("verify", 1);
    private boolean closed;

    public SkinService(ProfileStore profiles, SkinCatalog catalog, Function<BotId, ?> onlineSession,
                       Executor game, GameProfileRepository repository, SessionService sessionService,
                       LongSupplier millis) {
        this(profiles, catalog, onlineSession, onlineSession, game, repository, sessionService, millis);
    }

    public SkinService(ProfileStore profiles, SkinCatalog catalog, Function<BotId, ?> onlineSession,
                       Function<BotId, ?> receiptSession, Executor game, GameProfileRepository repository,
                       SessionService sessionService, LongSupplier millis) {
        this.profiles = profiles;
        this.catalog = catalog;
        this.onlineSession = onlineSession;
        this.receiptSession = receiptSession;
        this.game = game;
        this.repository = repository;
        this.sessionService = sessionService;
        this.millis = millis;
    }

    private static ExecutorService pool(String name, int size) {
        return new ThreadPoolExecutor(size, size, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8),
                Thread.ofPlatform().daemon().name("minebot-skin-" + name, 0).factory());
    }

    private static CompletableFuture<Texture> submit(Executor pool, Supplier<Texture> work, int seconds) {
        try {
            return CompletableFuture.supplyAsync(work, pool).completeOnTimeout(null, seconds, TimeUnit.SECONDS);
        } catch (RejectedExecutionException busy) {
            return CompletableFuture.completedFuture(null);
        }
    }

    private void requireThread() {
        if (Thread.currentThread() != thread || closed) throw new IllegalStateException("Active server thread required");
    }

    public List<String> list() { return catalog.names(); }

    /** Caller has already resolved a single target through the authenticated owner's registry. */
    public CompletionStage<Boolean> select(BotId id, String skin) {
        return select(id, skin, () -> {});
    }

    public CompletionStage<Boolean> select(BotId id, String skin, Runnable onWriteFailure) {
        requireThread();
        var entry = catalog.find(skin);
        if (entry == null) throw new IllegalArgumentException("Unknown skin. Try {skin list}.");
        Object session = onlineSession.apply(id);
        if (session == null) throw new IllegalArgumentException("Companion is offline.");
        var request = new Request(entry.name(), new CompletableFuture<>());
        var previous = pending.put(id, request);
        if (previous != null) previous.result().complete(false);
        failed.remove(id);
        var names = repository;
        var auth = sessionService;
        submit(lookups, () -> lookup(names, auth, entry), 30).handleAsync((texture, error) -> {
            if (closed || pending.get(id) != request) return null;
            Object authorized = onlineSession.apply(id);
            if (profiles.writeFailed()) {
                // This lookup may have superseded the write that disabled profile routing.
                failWrite(id, session, request, onWriteFailure);
            } else if (session != authorized) {
                pending.remove(id);
                request.result().complete(false);
            } else if (texture == null || error != null) {
                pending.remove(id);
                failed.add(id);
                request.result().complete(false);
            } else {
                saveSelection(id, session, request, texture, onWriteFailure);
            }
            return null;
        }, game).exceptionally(rejected -> {
            request.result().complete(false);
            return null;
        });
        return request.result().minimalCompletionStage();
    }

    private void failWrite(BotId id, Object session, Request request, Runnable onWriteFailure) {
        request.result().complete(false);
        // Completion itself can retire the request. Only the original live session may receive a notice.
        if (!closed && pending.remove(id, request) && session == receiptSession.apply(id)) onWriteFailure.run();
    }

    private void saveSelection(BotId id, Object session, Request request, Texture texture, Runnable onWriteFailure) {
        CompletionStage<Void> write;
        try {
            write = profiles.saveTextureAsync(id, request.name(), texture);
        } catch (IllegalArgumentException unavailable) {
            failWrite(id, session, request, onWriteFailure);
            return;
        }
        // An admission during the write must wait for this exact choice, not reverify unsaved data.
        var check = new Check(texture, true);
        replaceCheck(id, check);
        write.handleAsync((ignored, failure) -> {
            if (closed || checked.get(id) != check) return null;
            check.result.complete(failure == null ? Optional.of(property(texture)) : Optional.empty());
            if (failure != null) failWrite(id, session, request, onWriteFailure);
            else if (pending.remove(id, request)) request.result().complete(session == receiptSession.apply(id));
            return null;
        }, game).exceptionally(rejected -> {
            check.result.complete(Optional.empty());
            request.result().complete(false);
            return null;
        });
    }

    /** Offline reset is allowed. Revoke outstanding results before clearing the saved choice. */
    public void reset(BotId id) {
        resetAsync(id);
    }

    public CompletionStage<Void> resetAsync(BotId id) {
        requireThread();
        var request = pending.remove(id);
        failed.remove(id);
        try {
            var write = profiles.saveTextureAsync(id, null, null);
            var reset = new Check(null, true);
            replaceCheck(id, reset);
            write.whenComplete((ignored, failure) -> reset.result.complete(Optional.empty()));
            return write;
        } catch (IllegalArgumentException unavailable) {
            replaceCheck(id, null);
            throw unavailable;
        } finally {
            if (request != null) request.result().complete(false);
        }
    }

    private void replaceCheck(BotId id, Check next) {
        var old = next == null ? checked.remove(id) : checked.put(id, next);
        if (old != null) old.result.complete(Optional.empty());
    }

    /** Verify persisted metadata without resolving any player. authlib may wait for its initial key set. */
    public CompletionStage<Optional<Property>> restore(BotId id) {
        requireThread();
        var profile = profiles.get(id);
        var entry = catalog.find(profile.skin());
        var cache = profile.texture();
        if (entry == null || cache == null) return CompletableFuture.completedFuture(Optional.empty());
        var old = checked.get(id);
        if (old != null && cache.equals(old.source) && millis.getAsLong() < old.retryAt)
            return old.result.minimalCompletionStage();
        var check = new Check(cache, false);
        replaceCheck(id, check);
        var auth = sessionService;
        // The writer may disable this profile between verification and the game-thread check.
        // Complete the caller's stage even if that check throws or shutdown rejects the callback.
        submit(verifier, () -> verify(auth, entry, cache), 2).handleAsync((valid, error) -> {
            if (closed || checked.get(id) != check) return null;
            boolean current = valid != null && error == null && cache.equals(profiles.get(id).texture());
            // The initial key set can be temporarily unavailable. Retry only on demand.
            if (!current) check.retryAt = millis.getAsLong() + 5000;
            return current ? property(valid) : null;
        }, game).whenComplete((property, failure) -> check.result.complete(Optional.ofNullable(property)));
        return check.result.minimalCompletionStage();
    }

    /** Never exposes data pending verification. Read again at admission in case of reset. */
    public Optional<Property> texture(BotId id) {
        requireThread();
        var check = checked.get(id);
        return check != null && check.source != null && check.source.equals(profiles.get(id).texture())
                ? check.result.getNow(Optional.empty()) : Optional.empty();
    }

    public String status(BotId id) {
        requireThread();
        var request = pending.get(id);
        var profile = profiles.get(id);
        var check = checked.get(id);
        if (check != null && check.saving && !check.result.isDone())
            return "Saving " + (profile.skin() == null ? "default skin" : profile.skin()) + ".";
        String state = request != null ? "Loading " + request.name() + ". "
                : failed.contains(id) ? "Skin lookup or verification failed. " : "";
        var restored = restore(id).toCompletableFuture();
        if (!restored.isDone()) return state + "Checking cached skin.";
        if (restored.resultNow().isPresent()) return state + "Selected " + profile.skin() + " for next join.";
        return state + (profile.skin() == null ? "" : "Cached skin unavailable. ") + "Default skin for next join.";
    }

    private static Texture lookup(GameProfileRepository repository, SessionService sessionService,
                                  SkinCatalog.Entry entry) {
        var source = repository.findProfileByName(entry.player()).orElse(null);
        if (source == null || !entry.player().equalsIgnoreCase(source.name())
                || source.id() == null || source.id().equals(new UUID(0, 0))) return null;
        var result = sessionService.fetchProfile(source.id(), true);
        if (result == null) return null;
        var profile = result.profile();
        if (!source.id().equals(profile.id()) || !entry.player().equalsIgnoreCase(profile.name())) return null;
        var values = profile.properties().get("textures");
        var packed = sessionService.getPackedTextures(profile);
        if (values.size() != 1 || packed == null || !values.contains(packed)
                || !"textures".equals(packed.name())) return null;
        return verify(sessionService, entry, new Texture(source.id(), packed.value(), packed.signature()));
    }

    private static Property property(Texture cache) {
        return new Property("textures", cache.value(), cache.signature());
    }

    private static Texture verify(SessionService sessionService, SkinCatalog.Entry entry, Texture cache) {
        if (cache.value() == null || cache.value().length() > 8192
                || cache.signature() == null || cache.signature().length() > 2048 || cache.signature().isBlank())
            return null;
        try {
            var bytes = Base64.getDecoder().decode(cache.value());
            var json = ProfileStore.readObject(new InputStreamReader(
                    new ByteArrayInputStream(bytes), StandardCharsets.UTF_8.newDecoder()));
            var name = json.getAsJsonPrimitive("profileName");
            var id = json.getAsJsonPrimitive("profileId");
            if (!name.isString() || !entry.player().equalsIgnoreCase(name.getAsString())
                    || !id.isString() || !cache.source().toString().replace("-", "").equalsIgnoreCase(id.getAsString()))
                return null;
            var url = json.getAsJsonObject("textures").getAsJsonObject("SKIN").getAsJsonPrimitive("url");
            if (!url.isString() || !url.getAsString().matches("https?://textures\\.minecraft\\.net/texture/[a-f0-9]{32,64}"))
                return null;
            var decoded = sessionService.unpackTextures(property(cache));
            if (decoded.signatureState() != SignatureState.SIGNED || decoded.skin() == null
                    || !url.getAsString().equals(decoded.skin().getUrl())) return null;
            return cache;
        } catch (IOException | RuntimeException malformed) {
            return null;
        }
    }

    @Override public void close() {
        requireThread();
        closed = true;
        lookups.shutdownNow();
        verifier.shutdownNow();
        pending.values().forEach(request -> request.result().complete(false));
        checked.values().forEach(check -> check.result.complete(Optional.empty()));
        pending.clear();
        checked.clear();
    }
}
