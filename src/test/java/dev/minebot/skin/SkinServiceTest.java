package dev.minebot.skin;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.*;
import com.mojang.authlib.minecraft.*;
import com.mojang.authlib.properties.*;
import com.mojang.authlib.services.ProfileResult;
import com.mojang.authlib.services.response.NameAndId;
import dev.minebot.bot.*;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.junit.jupiter.api.Assertions.*;

class SkinServiceTest {
    @TempDir Path world;
    final BotId scout = new BotId(new UUID(0, 11));
    final UUID owner = new UUID(0, 1);
    final UUID fox = new UUID(0, 31);
    final UUID copper = new UUID(0, 32);
    final Thread server = Thread.currentThread();
    final BlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
    final CountDownLatch start = new CountDownLatch(1), release = new CountDownLatch(1);
    final AtomicInteger queries = new AtomicInteger();
    Object session = new Object();
    boolean revoked;
    static final String URL = "http://textures.minecraft.net/texture/" + "a".repeat(64);
    static final String CATALOG = """
            {"skins":[{"name":"Frostfox","player":"ExampleFox"},{"name":"Copper","player":"ExampleCopper"}]}
            """;
    volatile boolean offline;
    volatile SignatureState state = SignatureState.SIGNED;
    volatile Property replacement;

    @BeforeEach void configure() throws Exception {
        Files.writeString(world.resolve("skins.json"), CATALOG);
    }

    @AfterEach void unblock() { release.countDown(); }

    Property texture(UUID id, String name) {
        String json = """
                {"profileId":"%s","profileName":"%s","textures":{"SKIN":{"url":"%s"}}}
                """.formatted(id.toString().replace("-", ""), name, URL);
        return new Property("textures", Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)), "c2ln");
    }

    SkinService service(ProfileStore profiles) {
        return service(profiles, id -> {
            assertSame(server, Thread.currentThread());
            // Like SessionManager.body(), the authorization check depends on a usable profile.
            if (revoked) return null;
            try {
                profiles.get(id);
            } catch (IllegalArgumentException disabled) {
                return null;
            }
            return session;
        });
    }

    SkinService service(ProfileStore profiles, java.util.function.Function<BotId, ?> authorized) {
        var repository = (GameProfileRepository) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{GameProfileRepository.class}, (proxy, method, args) -> {
                    assertNotSame(server, Thread.currentThread());
                    assertEquals("findProfileByName", method.getName());
                    queries.incrementAndGet();
                    if (offline) throw new IllegalStateException("private diagnostic");
                    String name = (String) args[0];
                    if ("ExampleFox".equals(name)) {
                        start.countDown();
                        release.await(5, TimeUnit.SECONDS);
                        return Optional.of(new NameAndId(fox, name));
                    }
                    assertEquals("ExampleCopper", name);
                    return Optional.of(new NameAndId(copper, name));
                });
        var auth = (SessionService) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{SessionService.class}, (proxy, method, args) -> {
                    assertNotSame(server, Thread.currentThread());
                    return switch (method.getName()) {
                        case "fetchProfile" -> {
                            assertEquals(true, args[1]);
                            UUID id = (UUID) args[0];
                            String name = id.equals(fox) ? "ExampleFox" : "ExampleCopper";
                            var p = replacement == null ? texture(id, name) : replacement;
                            yield new ProfileResult(new GameProfile(id, name,
                                    new PropertyMap(ImmutableMultimap.of("textures", p))));
                        }
                        case "getPackedTextures" -> ((GameProfile) args[0]).properties().get("textures").iterator().next();
                        case "unpackTextures" -> new MinecraftProfileTextures(
                                new MinecraftProfileTexture(URL, Map.of()), null, null, state);
                        default -> fail(method.getName());
                    };
                });
        return new SkinService(profiles, SkinCatalog.load(world.resolve("skins.json")), authorized, id -> {
            assertSame(server, Thread.currentThread());
            return session;
        }, queue::add, repository, auth, () -> now);
    }

    <T> T finish(CompletionStage<T> result) throws Exception {
        var stage = result.toCompletableFuture();
        while (!stage.isDone()) drainOne();
        return stage.resultNow();
    }

    Runnable callback() throws Exception {
        var task = queue.poll(3, TimeUnit.SECONDS);
        assertNotNull(task, "Missing server callback");
        return task;
    }

    void drainOne() throws Exception { callback().run(); }

    void disableWriter(ProfileStore profiles) throws Exception {
        Files.createDirectory(world.resolve("minebot/profiles.json.tmp"));
        profiles.save(scout, "Guide", profiles.get(scout).skin());
        assertThrows(CompletionException.class, () -> profiles.flush().join());
        assertThrows(IllegalArgumentException.class, () -> profiles.get(scout));
    }

    void seedCache() throws Exception {
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            assertTrue(finish(skins.select(scout, "Copper")));
        }
    }

    @Test void selectionDoesNotAcknowledgeItsOwnFailedWrite() throws Exception {
        seedCache();
        var file = world.resolve("minebot/profiles.json");
        byte[] original = Files.readAllBytes(file);
        var profiles = ProfileStore.open(world);
        try (var skins = service(profiles)) {
            release.countDown();
            Files.createDirectory(file.resolveSibling("profiles.json.tmp"));
            assertFalse(finish(skins.select(scout, "Frostfox")));
            assertThrows(CompletionException.class, () -> profiles.flush().join());
            assertThrows(IllegalArgumentException.class, () -> profiles.get(scout));
        } finally {
            assertThrows(CompletionException.class, profiles::close);
        }
        assertArrayEquals(original, Files.readAllBytes(file));
        try (var recovered = ProfileStore.open(world); var skins = service(recovered)) {
            assertEquals("Copper", recovered.get(scout).skin());
            assertEquals(texture(copper, "ExampleCopper"), finish(skins.restore(scout)).orElseThrow());
        }
    }

    @Test void resetRevokesSelectionEvenWhenItsWriteReceiptIsAlreadyQueued() throws Exception {
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            var selecting = skins.select(scout, "Copper").toCompletableFuture();
            drainOne(); // Accept the verified texture, hold the writer's server-thread receipt.
            assertFalse(selecting.isDone());
            assertTrue(skins.status(scout).startsWith("Saving "));
            assertTrue(skins.texture(scout).isEmpty());
            var receipt = callback();
            skins.reset(scout);
            assertFalse(selecting.resultNow());
            receipt.run();
            assertTrue(skins.texture(scout).isEmpty());
            assertTrue(finish(skins.restore(scout)).isEmpty());
        }
        try (var recovered = ProfileStore.open(world)) {
            assertNull(recovered.get(scout).texture());
        }
    }

    @Test void shutdownRetiresUnacknowledgedWriteAndAdmission() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var skins = service(profiles);
            var selecting = skins.select(scout, "Copper").toCompletableFuture();
            drainOne();
            var joining = skins.restore(scout).toCompletableFuture();
            assertFalse(joining.isDone());
            var receipt = callback();
            skins.close();
            assertFalse(selecting.resultNow());
            assertTrue(joining.resultNow().isEmpty());
            receipt.run();
            assertFalse(selecting.resultNow());
        }
    }

    @Test void lateWriteReceiptCannotReplaceANewerSelection() throws Exception {
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            var first = skins.select(scout, "Copper").toCompletableFuture();
            drainOne();
            var late = callback();
            release.countDown();
            var next = skins.select(scout, "Frostfox");
            assertFalse(first.resultNow());
            assertTrue(finish(next));
            late.run();
            assertEquals("Selected Frostfox for next join.", skins.status(scout));
            assertEquals(texture(fox, "ExampleFox"), skins.texture(scout).orElseThrow());
        }
    }

    @Test void failedSecondCompanionWriteDoesNotFailAnEarlierCommit() throws Exception {
        var nova = new BotId(new UUID(0, 12));
        var profiles = ProfileStore.open(world);
        var notices = new ArrayList<BotId>();
        try (var skins = service(profiles)) {
            var first = skins.select(scout, "Copper", () -> notices.add(scout)).toCompletableFuture();
            drainOne();
            var receipt = callback();
            Files.createDirectory(world.resolve("minebot/profiles.json.tmp"));
            assertFalse(finish(skins.select(nova, "Copper", () -> notices.add(nova))));
            receipt.run();
            assertTrue(first.resultNow());
            assertEquals(List.of(nova), notices);
        } finally {
            assertThrows(CompletionException.class, profiles::close);
        }
        try (var reopened = ProfileStore.open(world)) {
            assertEquals("Copper", reopened.get(scout).skin());
            assertNull(reopened.get(nova).skin());
        }
    }

    @Test void newestLookupReportsFailureOfTheWriteItSuperseded() throws Exception {
        var profiles = ProfileStore.open(world);
        var notices = new ArrayList<String>();
        var gate = new CompletableFuture<Void>();
        try (var skins = service(profiles)) {
            var field = ProfileStore.class.getDeclaredField("writer");
            field.setAccessible(true);
            ((Executor) field.get(profiles)).execute(gate::join);
            Files.createDirectory(world.resolve("minebot/profiles.json.tmp"));
            var old = skins.select(scout, "Copper", () -> notices.add("old"));
            drainOne();
            var latest = skins.select(scout, "Frostfox", () -> notices.add("latest"));
            assertTrue(start.await(2, TimeUnit.SECONDS));
            assertFalse(old.toCompletableFuture().resultNow());
            gate.complete(null);
            drainOne(); // Copper failed after being superseded, while Frostfox is still loading.
            assertTrue(notices.isEmpty());
            release.countDown();
            assertFalse(finish(latest));
            assertEquals(List.of("latest"), notices);
        } finally {
            gate.complete(null);
            assertThrows(CompletionException.class, profiles::close);
        }
    }

    enum ReceiptSession { ORIGINAL, LEFT, REPLACED }

    void changeSession(ReceiptSession state) {
        if (state == ReceiptSession.LEFT) session = null;
        if (state == ReceiptSession.REPLACED) session = new Object();
    }

    @ParameterizedTest(name = "{displayName} {0}")
    @EnumSource(ReceiptSession.class)
    void delayedLookupOnlyReportsAnotherBotsWriteFailureToItsOriginalSession(ReceiptSession state) throws Exception {
        var profiles = ProfileStore.open(world);
        var notices = new AtomicInteger();
        try (var skins = service(profiles)) {
            var selecting = skins.select(scout, "Copper", notices::incrementAndGet).toCompletableFuture();
            var found = callback();
            changeSession(state);
            Files.createDirectory(world.resolve("minebot/profiles.json.tmp"));
            profiles.save(new BotId(new UUID(0, 12)), "Nova", null);
            assertThrows(CompletionException.class, () -> profiles.flush().join());
            found.run();
            assertFalse(selecting.resultNow());
            assertEquals(state == ReceiptSession.ORIGINAL ? 1 : 0, notices.get());
        } finally {
            assertThrows(CompletionException.class, profiles::close);
        }
    }

    @ParameterizedTest(name = "{displayName} {0}")
    @EnumSource(ReceiptSession.class)
    void failedWriteOnlyNotifiesItsOriginalSession(ReceiptSession state) throws Exception {
        var profiles = ProfileStore.open(world);
        var notices = new AtomicInteger();
        try (var skins = service(profiles)) {
            Files.createDirectory(world.resolve("minebot/profiles.json.tmp"));
            var selecting = skins.select(scout, "Copper", notices::incrementAndGet).toCompletableFuture();
            drainOne();
            var receipt = callback();
            changeSession(state);
            receipt.run();
            assertFalse(selecting.resultNow());
            assertEquals(state == ReceiptSession.ORIGINAL ? 1 : 0, notices.get());
        } finally {
            assertThrows(CompletionException.class, profiles::close);
        }
    }

    @ParameterizedTest(name = "{displayName} {0}")
    @EnumSource(ReceiptSession.class)
    void immediatelyRejectedWriteChecksTheSessionAgain(ReceiptSession state) throws Exception {
        var profiles = ProfileStore.open(world);
        var notices = new AtomicInteger();
        Object authorized = session;
        try (var skins = service(profiles, id -> authorized)) {
            var selecting = skins.select(scout, "Copper", notices::incrementAndGet).toCompletableFuture();
            var found = callback();
            // Simulate a store that became unavailable just after the caller checked authorization.
            profiles.close();
            changeSession(state);
            found.run();
            assertFalse(selecting.resultNow());
            assertEquals(state == ReceiptSession.ORIGINAL ? 1 : 0, notices.get());
        }
    }

    @Test void failedWriteReceiptAfterShutdownStaysSilentAndSettled() throws Exception {
        var profiles = ProfileStore.open(world);
        var notices = new AtomicInteger();
        var skins = service(profiles);
        try {
            Files.createDirectory(world.resolve("minebot/profiles.json.tmp"));
            var selecting = skins.select(scout, "Copper", notices::incrementAndGet).toCompletableFuture();
            drainOne();
            var receipt = callback();
            skins.close();
            assertFalse(selecting.resultNow());
            receipt.run();
            assertFalse(selecting.resultNow());
            assertEquals(0, notices.get());
        } finally {
            assertThrows(CompletionException.class, profiles::close);
        }
    }

    @Test void successfulReceiptStillRequiresTheOriginalSession() throws Exception {
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            var first = skins.select(scout, "Copper").toCompletableFuture();
            drainOne();
            var receipt = callback();
            session = new Object();
            receipt.run();
            assertFalse(first.resultNow());
        }
    }

    @Test void sameSessionCannotWriteAfterLosingAuthorization() throws Exception {
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            var first = skins.select(scout, "Copper");
            var verified = callback();
            revoked = true;
            verified.run();
            assertFalse(finish(first));
            assertNull(profiles.get(scout).skin());
        }
    }

    @Test void writerFailureAfterVerificationCompletesRestoreWithoutTexture() throws Exception {
        seedCache();
        var profiles = ProfileStore.open(world);
        try (var skins = service(profiles)) {
            var restoring = skins.restore(scout).toCompletableFuture();
            var verified = callback();
            disableWriter(profiles);
            verified.run();
            assertTrue(restoring.isDone());
            assertTrue(restoring.resultNow().isEmpty());
            assertThrows(IllegalArgumentException.class, () -> profiles.get(scout));
        } finally {
            assertThrows(CompletionException.class, profiles::close);
        }
    }

    @Test void writerFailureAfterLookupCompletesSelectionWithFailure() throws Exception {
        var profiles = ProfileStore.open(world);
        try (var skins = service(profiles)) {
            var selecting = skins.select(scout, "Copper").toCompletableFuture();
            var found = callback();
            disableWriter(profiles);
            found.run();
            assertTrue(selecting.isDone());
            assertFalse(selecting.resultNow());
            assertThrows(IllegalArgumentException.class, () -> profiles.get(scout));
        } finally {
            assertThrows(CompletionException.class, profiles::close);
        }
    }

    @Test void failedResetStillRetiresPendingResults() throws Exception {
        seedCache();
        var profiles = ProfileStore.open(world);
        try (var skins = service(profiles)) {
            var restoring = skins.restore(scout).toCompletableFuture();
            var selecting = skins.select(scout, "Copper").toCompletableFuture();
            var first = callback();
            var second = callback();
            disableWriter(profiles);
            assertThrows(IllegalArgumentException.class, () -> skins.reset(scout));
            assertTrue(selecting.isDone() && restoring.isDone());
            first.run();
            second.run();
            assertFalse(selecting.resultNow());
            assertTrue(restoring.resultNow().isEmpty());
            assertThrows(IllegalArgumentException.class, () -> profiles.get(scout));
        } finally {
            assertThrows(CompletionException.class, profiles::close);
        }
    }

    @Test void queuedCallbacksAfterShutdownCannotReopenRequests() throws Exception {
        seedCache();
        try (var profiles = ProfileStore.open(world)) {
            var skins = service(profiles);
            var restoring = skins.restore(scout).toCompletableFuture();
            var selecting = skins.select(scout, "Frostfox").toCompletableFuture();
            var verified = callback();
            assertTrue(start.await(2, TimeUnit.SECONDS));
            skins.close();
            assertTrue(restoring.resultNow().isEmpty());
            assertFalse(selecting.resultNow());
            release.countDown();
            verified.run();
            drainOne();
            assertEquals("Copper", profiles.get(scout).skin());
        }
    }

    @Test void ignoreLateTexture() throws Exception {
        var file = Files.writeString(world.resolve("bots.json"), """
            {"bots":[{"id":"%s","owner":"%s","name":"MB-Scout","world":"w","body":"%s",
              "camp":{"dimension":"minecraft:overworld","x":0,"y":80,"z":0}}]}
            """.formatted(scout.value(), owner, new UUID(0, 21)));
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            var registry = BotRegistry.load(file, "w", profiles, (binding, name) -> BotRegistry.Verdict.VERIFIED);
            var first = skins.select(scout, "Frostfox");
            assertTrue(start.await(2, TimeUnit.SECONDS));
            var next = skins.select(scout, "copper");
            registry.rename(owner, scout, "Guide");
            assertTrue(finish(next));
            release.countDown();
            drainOne();
            assertFalse(finish(first));
            assertEquals("Copper", profiles.get(scout).skin());
            registry.rename(owner, scout, "Beacon");
            assertEquals(texture(copper, "ExampleCopper"), skins.texture(scout).orElseThrow());
        }
        offline = true;
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            var registry = BotRegistry.load(file, "w", profiles, (binding, name) -> BotRegistry.Verdict.VERIFIED);
            assertEquals(List.of(scout), registry.resolve(owner, "Beacon"));
            assertEquals(new UUID(0, 21), registry.binding(owner, scout).body());
            assertEquals("Copper", profiles.get(scout).skin());
            assertEquals(texture(copper, "ExampleCopper"), finish(skins.restore(scout)).orElseThrow());
            assertEquals(2, queries.get(), "Cache restore may not resolve a player");
            assertFalse(finish(skins.select(scout, "Frostfox")));
            assertTrue(skins.status(scout).contains("Copper"));
            assertFalse(skins.status(scout).contains("private diagnostic"));
            assertEquals(texture(copper, "ExampleCopper"), skins.texture(scout).orElseThrow());
        }
    }

    @Test void signaturesAndSourceMustMatchBeforeSavingOrRestoring() throws Exception {
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            for (var bad : List.of(SignatureState.UNSIGNED, SignatureState.INVALID)) {
                state = bad;
                assertFalse(finish(skins.select(scout, "Copper")));
            }
            state = SignatureState.SIGNED;
            for (Property p : List.of(texture(fox, "ExampleCopper"), texture(copper, "ExampleFox"),
                    new Property("textures", "bad"), new Property("textures", "A".repeat(20000), "sig"),
                    new Property("textures", "not-base64", "sig"))) {
                replacement = p;
                assertFalse(finish(skins.select(scout, "Copper")));
                assertNull(profiles.get(scout).skin());
            }
            replacement = null;
            assertTrue(finish(skins.select(scout, "Copper")));
        }
        state = SignatureState.INVALID;
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            assertTrue(finish(skins.restore(scout)).isEmpty());
            assertTrue(skins.texture(scout).isEmpty());
        }
        state = SignatureState.SIGNED;
        Files.writeString(world.resolve("skins.json"), CATALOG.replace("ExampleCopper", "OtherName"));
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            assertTrue(finish(skins.restore(scout)).isEmpty());
            assertTrue(skins.texture(scout).isEmpty());
        }
    }

    @Test void offlineResetInvalidatesOutstandingLookupsAndSurvivesReopen() throws Exception {
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            assertTrue(finish(skins.select(scout, "Copper")));
            var old = skins.select(scout, "Frostfox");
            assertTrue(start.await(2, TimeUnit.SECONDS));
            session = null;
            skins.reset(scout);
            assertThrows(IllegalArgumentException.class, () -> skins.select(scout, "Copper"));
            release.countDown();
            drainOne();
            assertFalse(finish(old));
            assertTrue(skins.texture(scout).isEmpty());
        }
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            assertNull(profiles.get(scout).skin());
            assertTrue(finish(skins.restore(scout)).isEmpty());
        }
    }

    @Test void repeatedSelectionAndResetStayLocalToOneCompanion() throws Exception {
        var nova = new BotId(new UUID(0, 12));
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            release.countDown();
            assertTrue(finish(skins.select(nova, "Frostfox")));
            assertTrue(finish(skins.select(scout, "Copper")));
            assertTrue(finish(skins.select(scout, "Copper")));
            assertEquals(texture(copper, "ExampleCopper"), skins.texture(scout).orElseThrow());
            skins.reset(scout);
            assertEquals(texture(fox, "ExampleFox"), skins.texture(nova).orElseThrow());
        }
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            var verification = skins.restore(nova);
            skins.reset(nova);
            drainOne();
            assertTrue(finish(verification).isEmpty());
            assertTrue(skins.texture(nova).isEmpty());
        }
    }

    long now;

    @Test void cacheRecoversAfterKeyServiceReturnsWithoutPlayerLookup() throws Exception {
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            assertTrue(finish(skins.select(scout, "Copper")));
        }
        offline = true;
        state = SignatureState.INVALID;
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            assertTrue(finish(skins.restore(scout)).isEmpty());
            state = SignatureState.SIGNED;
            assertTrue(finish(skins.restore(scout)).isEmpty());
            now += 5001;
            assertTrue(skins.texture(scout).isEmpty());
            assertEquals(texture(copper, "ExampleCopper"), finish(skins.restore(scout)).orElseThrow());
            assertEquals(1, queries.get());
        }
    }

    @Test void shutdownCanDiscardBlockedLookupWithoutWaitingForNetwork() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var skins = service(profiles);
            var old = skins.select(scout, "Frostfox");
            assertTrue(start.await(2, TimeUnit.SECONDS));
            assertTimeout(java.time.Duration.ofSeconds(1), skins::close);
            assertFalse(old.toCompletableFuture().resultNow());
            assertNull(profiles.get(scout).skin());
        }
    }

    @Test void lateLookupDoesNotCrossSessions() throws Exception {
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            var old = skins.select(scout, "Frostfox");
            assertTrue(start.await(2, TimeUnit.SECONDS));
            session = new Object();
            release.countDown();
            assertFalse(finish(old));
            assertNull(profiles.get(scout).skin());
        }
    }

    @Test void strictCatalogAndMalformedInputNeverResolvePlayers() throws Exception {
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            assertEquals(List.of("Frostfox", "Copper"), skins.list());
            for (var bad : List.of("ExampleFox", "unknown", "https://example.invalid", "x".repeat(10000)))
                assertThrows(IllegalArgumentException.class, () -> skins.select(scout, bad));
            assertEquals(0, queries.get());
        }
        for (String invalid : List.of(CATALOG.replace("Copper\"", "FROSTFOX\""),
                CATALOG.replace("ExampleFox", "http://a"), CATALOG.replace("ExampleFox", "a".repeat(17)),
                CATALOG.replace("\"name\"", "\"name\":\"x\",\"name\""), " ".repeat(17_000) + CATALOG,
                CATALOG.replace("\"name\"", "\"url\":\"x\",\"name\""))) {
            Files.writeString(world.resolve("skins.json"), invalid);
            try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
                assertTrue(skins.list().isEmpty());
            }
        }
    }

    @Test void malformedOptionalCacheDoesNotQuarantineValidAlias() throws Exception {
        Files.writeString(Files.createDirectories(world.resolve("minebot")).resolve("profiles.json"), """
            {"profiles":[{"id":"%s","alias":"Guide","skin":"Copper","texture":{"source":"bad","value":[]}}]}
            """.formatted(scout.value()));
        try (var profiles = ProfileStore.open(world); var skins = service(profiles)) {
            assertEquals("Guide", profiles.get(scout).alias());
            assertTrue(finish(skins.restore(scout)).isEmpty());
            assertTrue(skins.texture(scout).isEmpty());
        }
    }
}
