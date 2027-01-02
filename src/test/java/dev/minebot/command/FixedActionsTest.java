package dev.minebot.command;

import dev.minebot.bot.BotId;
import dev.minebot.bot.BotRegistry;
import dev.minebot.bot.ProfileStore;
import dev.minebot.skin.SkinCatalog;
import dev.minebot.skin.SkinService;
import dev.minebot.task.Step;
import dev.minebot.task.TaskSlot;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class FixedActionsTest {
    @TempDir Path world;
    final UUID owner = new UUID(0, 1);
    final UUID friend = new UUID(0, 2);
    final BotId scout = new BotId(new UUID(0, 11));
    final BotId nova = new BotId(new UUID(0, 12));

    private static String route(BotRegistry registry, UUID owner, String tail,
                                java.util.function.BiFunction<BotId, FixedActions.SessionAction, String> session) {
        return FixedRoute.route(registry, owner, tail, session, (id, step) -> fail("Unexpected skill " + step),
                (id, words) -> fail("Unexpected skin"));
    }

    @Test void onlyExactBoundMiningOrdersCanDispatch() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            var received = new ArrayList<Step>();
            for (int count = 1; count <= 8; count++) {
                var tail = "command mine MB-Scout iron " + count;
                FixedRoute.route(registry, owner, tail, (id, action) -> fail("Unexpected action"), (id, step) -> {
                    assertEquals(List.of(scout), id);
                    received.add(step);
                    return "ok";
                }, (id, words) -> fail("Unexpected skin"));
                assertEquals(new Step("mine_iron", "pointed", count), received.getLast());
                assertThrows(IllegalArgumentException.class, () -> route(registry, friend, tail,
                        (id, action) -> fail("Unauthorized mining")));
            }
            assertEquals(8, received.size());
            for (var text : List.of("mine MB-Scout iron 0", "mine MB-Scout iron 01", "mine MB-Scout gold 1", "mine MB-Scout iron 1 now"))
                assertThrows(IllegalArgumentException.class, () -> route(registry, owner, text,
                        (id, action) -> fail("Invalid command")));
        }
    }

    BotRegistry registry(ProfileStore profiles) throws IOException {
        var config = Files.writeString(world.resolve("bots.json"), """
            {"bots":[%s,%s]}
            """.formatted(row(scout, owner, 21, "MB-Scout"), row(nova, friend, 22, "MB-Nova")));
        return BotRegistry.load(config, "fixture", profiles, (b, name) -> BotRegistry.Verdict.VERIFIED);
    }

    String row(BotId id, UUID player, int body, String name) {
        return """
            {"world":"fixture","id":"%s","owner":"%s","body":"%s","name":"%s",
             "camp":{"dimension":"minecraft:overworld","x":0,"y":72,"z":0}}
            """.formatted(id.value(), player, new UUID(0, body), name);
    }

    @Test void dedicatedChatCanStillRouteAndResetAPanelIncompatibleAlias() throws IOException {
        var config = Files.writeString(world.resolve("bots.json"), """
                {"bots":[%s,%s]}
                """.formatted(row(scout, owner, 21, "MB-Scout"), row(nova, owner, 22, "Nova")));
        try (var profiles = ProfileStore.open(world)) {
            var registry = BotRegistry.load(config, "fixture", profiles, (b, name) -> BotRegistry.Verdict.VERIFIED);
            route(registry, owner, "rename MB-Scout Atlas!", (id, action) -> fail());
        }
        try (var profiles = ProfileStore.open(world)) {
            var registry = BotRegistry.load(config, "fixture", profiles, (b, name) -> BotRegistry.Verdict.VERIFIED);
            assertEquals(List.of(scout, nova), registry.resolve(owner, "all"));
            assertEquals(List.of(scout), registry.resolve(owner, "Atlas!"));
            assertEquals(List.of(nova), registry.resolve(owner, "Nova"));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(friend, "Atlas!"));
            route(registry, owner, "resetname Atlas!", (id, action) -> fail());
            profiles.flush().join();
            assertEquals(List.of(scout), registry.resolve(owner, "MB-Scout"));
        }
    }

    @Test void malformedRenameCannotTurnIntoAQuestionMarkOnDisk() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            for (String invalid : List.of("bad\ud800", "bad\udc00")) {
                assertThrows(IllegalArgumentException.class, () -> registry.save(owner, scout, invalid, "Copper"));
            }
            registry.save(friend, nova, "Nova", "Copper");
        }
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            assertEquals(List.of(nova), registry.resolve(friend, "Nova"));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "bad?"));
            assertEquals(List.of(scout), registry.resolve(owner, "MB-Scout"));
        }
    }

    @Test void malformedSkinCannotChangeAnExistingProfile() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            registry.save(owner, scout, "Scout", "Copper");
            profiles.flush().join();
            assertThrows(IllegalArgumentException.class, () -> registry.setSkin(owner, scout, "bad\ud800"));
            assertEquals(new ProfileStore.Profile("Scout", "Copper"), profiles.get(scout));
        }
    }

    @Test void preexistingEscapedSurrogatePreventsRewritingTheWorldProfiles() throws Exception {
        Path file = Files.createDirectories(world.resolve("minebot")).resolve("profiles.json");
        String original = """
            {"profiles":[{"id":"%s","alias":"broken\\ud800"},{"id":"%s","alias":"Nova"}]}
            """.formatted(scout.value(), nova.value());
        Files.writeString(file, original);
        assertThrows(IOException.class, () -> {
            try (var profiles = ProfileStore.open(world)) {
                registry(profiles).save(friend, nova, "NewNova", "Copper");
            }
        });
        assertEquals(original, Files.readString(file));
    }

    @Test void rejectBeforeSnapshot() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            registry.save(owner, scout, "Scout", "DefaultSkin");
            profiles.flush().join();
            var before = profiles.get(scout);
            for (var tail : List.of("Scout {}", "{join}", "leave MB-Scout", "join Missing",
                    "leave Scout,MB-Nova", "rename Scout,Missing New", "Scout {leave",
                    "Scout leave}", "Scout {leave} x", "Scout {{join}}", "rename Scout",
                    "join Scout extra", "mine Scout iron 9", "bridge Scout 0",
                    "mine Scout iron 2 extra", "skin Scout set", "bridge Scout 3\n",
                    "Hey Scout, leave", "rename Scout ＡＬＬ", "rename Scout MB-Nova")) {
                assertThrows(IllegalArgumentException.class, () -> route(registry, owner,
                        tail, (id, action) -> fail("Session action for " + tail)), tail);
            }
            assertThrows(IllegalArgumentException.class, () -> route(registry, friend,
                    "status Scout", (id, action) -> fail("Leaked status")));
            assertEquals(before, profiles.get(scout));
            assertEquals(List.of(scout), registry.resolve(owner, "Scout"));
        }
    }

    @Test void unavailableSkillsAndFreeTextRemainDistinct() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            for (var message : List.of("bridge MB-Scout 0", "mine MB-Scout iron 9")) {
                var invalid = assertThrows(IllegalArgumentException.class, () -> route(
                        registry, owner, message, (id, action) -> fail("Unexpected action")));
                assertTrue(invalid.getMessage().contains(message.startsWith("bridge") ? "1..5" : "1..8"));
            }
            for (var message : List.of("Don't stop", "Stop after mining", "Please follow me.")) {
                assertEquals(message, Order.parse("talk MB-Scout " + message).value());
                var unavailable = assertThrows(IllegalArgumentException.class, () -> route(
                        registry, owner, "MB-Scout " + message, (id, action) -> fail("Unexpected action")));
                assertFalse(unavailable.getMessage().contains(message));
            }
        }
    }

    @Test void bridgeAndConfirmAreLocalAndOwnerOnly() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            var observed = new ArrayList<Step>();
            for (String command : List.of("bridge MB-Scout 1", "bridge MB-Scout 2", "bridge MB-Scout 3",
                    "bridge MB-Scout 4", "bridge MB-Scout 5", "confirm MB-Scout")) {
                String tail = "command " + command;
                FixedRoute.route(registry, owner, tail, (id, action) -> fail("Unexpected action"), (id, step) -> {
                    assertEquals(List.of(scout), id);
                    observed.add(step);
                    return "accepted";
                }, (id, words) -> fail("Unexpected skin"));
                assertThrows(IllegalArgumentException.class, () -> FixedRoute.route(registry, friend, tail,
                        (id, action) -> fail("Wrong owner"), (id, step) -> fail("Wrong owner"),
                        (id, words) -> fail("Wrong owner")));
            }
            assertEquals(6, observed.size());
            for (int i = 1; i <= 5; i++) assertEquals(new Step("bridge", "pointed", i), observed.get(i - 1));
            assertEquals("confirm", observed.getLast().action());
        }
    }

    @Test void ownerCanOnlyRequestExactLocalMovement() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            var observed = new ArrayList<String>();
            for (String verb : List.of("follow", "return", "retreat")) {
                String tail = verb + " MB-Scout";
                route(registry, owner, tail, (id, action) -> {
                    assertEquals(scout, id);
                    observed.add(action.name());
                    return "online";
                });
                assertThrows(IllegalArgumentException.class, () -> route(
                        registry, friend, tail, (id, action) -> fail("Wrong owner")));
                assertThrows(IllegalArgumentException.class, () -> route(
                        registry, owner, verb + " MB-Scout now", (id, action) -> fail("Extra words")));
            }
            assertEquals(List.of("FOLLOW", "RETURN", "RETREAT"), observed);
        }
    }

    @Test void onlyBoundOwnerCanRequestExplicitLocalResume() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            for (String invalid : List.of("resume all", "resume MB-Scout now", "yes MB-Scout"))
                assertThrows(IllegalArgumentException.class, () -> route(
                        registry, owner, invalid, (id, action) -> fail("Unexpected action")));
            assertThrows(IllegalArgumentException.class, () -> route(
                    registry, friend, "resume MB-Scout", (id, action) -> fail("Wrong owner")));
            var observed = new ArrayList<String>();
            route(registry, owner, "resume MB-Scout", (id, action) -> {
                observed.add(action.name());
                return "online";
            });
            assertEquals(List.of("RESUME"), observed);
        }
    }

    @Test void ownerAttackIsRejectedLocallyEvenWhileWaiting() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            for (var target : List.of("player", "zombie")) {
                var rejected = assertThrows(IllegalArgumentException.class, () -> route(registry,
                        owner, "attack MB-Scout " + target, (id, action) -> fail("Attack changed a task")));
                assertTrue(rejected.getMessage().contains("/minebot help"));
            }
        }
    }

    @Test void emergencyStopReachesOnlyOwnedCompanions() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var second = new BotId(UUID.randomUUID());
            var config = Files.writeString(world.resolve("bots.json"), """
                {"bots":[%s,%s,%s]}
                """.formatted(row(scout, owner, 21, "MB-Scout"), row(nova, friend, 22, "MB-Nova"),
                    row(second, owner, 23, "MB-Other")));
            var registry = BotRegistry.load(config, "fixture", profiles, (b, name) -> BotRegistry.Verdict.VERIFIED);
            var stopped = new ArrayList<BotId>();
            route(registry, owner, "stop all", (id, action) -> {
                assertEquals(FixedActions.SessionAction.STOP, action);
                stopped.add(id);
                return "stopped";
            });
            assertEquals(List.of(scout, second), stopped);
            for (String tail : List.of("resume all", "confirm all", "skin all list",
                    "resetname MB-Scout,MB-Other", "rename MB-Scout,MB-Scout New",
                    "stop MB-Scout,MB-Nova", "stop MB-Scout,,MB-Other", "follow MB-Other,")) {
                assertThrows(IllegalArgumentException.class, () -> route(
                        registry, owner, tail, (id, action) -> fail("Unexpected action for " + tail)));
            }
            for (var verb : List.of("wait", "follow", "return", "retreat", "stop", "status", "leave", "join")) {
                var actions = new ArrayList<BotId>();
                route(registry, owner, verb + " MB-Other,MB-Scout,mb-other", (id, action) -> {
                    assertEquals(verb, action.name().toLowerCase(java.util.Locale.ROOT));
                    actions.add(id);
                    return "ok";
                });
                assertEquals(List.of(second, scout), actions);
            }
            var denial = assertThrows(IllegalArgumentException.class, () -> route(
                    registry, owner, "follow all", (id, action) -> { throw new IllegalArgumentException("Offline"); }));
            assertTrue(denial.getMessage().contains("MB-Scout") && denial.getMessage().contains("MB-Other"));
            var waited = new ArrayList<BotId>();
            route(registry, owner, "wait all", (id, action) -> {
                assertEquals(FixedActions.SessionAction.WAIT, action);
                waited.add(id);
                return "waiting";
            });
            assertEquals(List.of(scout, second), waited);
            var receipt = route(registry, owner, "stop MB-Scout,MB-Other", (id, action) -> {
                if (id.equals(scout)) throw new IllegalArgumentException("Unavailable.");
                return "stopped. Tossed 2 items.";
            });
            assertTrue(receipt.contains("MB-Other") && receipt.contains("Tossed 2 items."));
        }
    }

    @Test void onlyExplicitStopAndWaitRevokeThePendingTicket() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            var slot = new TaskSlot(scout, () -> {});
            java.util.function.BiFunction<BotId, FixedActions.SessionAction, String> session = (id, action) -> {
                switch (action) {
                    case STOP -> slot.stop();
                    case WAIT -> slot.waitHere();
                    case STATUS -> { }
                    default -> fail("Unexpected session change");
                }
                return slot.status();
            };
            var pending = slot.begin(UUID.randomUUID());
            route(registry, owner, "rename MB-Scout Scout", session);
            profiles.flush().join();
            assertTrue(route(registry, owner, "status Scout", session).contains("pending"));
            for (String tail : List.of("bridge Scout 0", "mine Scout iron 9", "stop Scout after mining",
                    "Don't Scout stop", "stop MB-Scout", "wait Scout now", "Scout {stop")) {
                assertThrows(IllegalArgumentException.class, () -> route(registry, owner, tail, session));
            }
            assertThrows(IllegalArgumentException.class, () -> route(registry, friend, "stop Scout", session));
            assertEquals(pending, slot.pending().orElseThrow());
            var plan = List.of(new Step("follow", "owner", 0));
            assertTrue(slot.accept(pending, plan));
            assertTrue(route(registry, owner, "wait Scout", session).contains("waiting"));
            assertTrue(slot.plan().isEmpty());
            var late = slot.begin(UUID.randomUUID());
            assertTrue(route(registry, owner, "stop Scout", session).contains("stopped"));
            assertFalse(slot.accept(late, plan));
        }
    }

    @Test void renameResetAndRejoinKeepIdentityAndSkin() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            registry.save(owner, scout, null, "Copper");
            var observed = new ArrayList<FixedActions.SessionAction>();
            java.util.function.BiFunction<BotId, FixedActions.SessionAction, String> session = (id, action) -> {
                assertEquals(scout, id);
                observed.add(action);
                return "offline";
            };
            assertTrue(route(registry, owner, "rename MB-Scout Scout", session).contains("Saving"));
            profiles.flush().join();
            route(registry, owner, "rename Scout MineBot", session);
            profiles.flush().join();
            assertThrows(IllegalArgumentException.class, () -> route(registry, owner, "status Scout", session));
            assertTrue(route(registry, owner, "status MineBot", session).contains("offline"));
            route(registry, owner, "join MineBot", session);
            route(registry, owner, "leave MineBot", session);
            route(registry, owner, "rename MineBot 小石頭", session);
            profiles.flush().join();
            assertEquals(new ProfileStore.Profile("小石頭", "Copper"), profiles.get(scout));
            registry.setSkin(owner, scout, "Frostfox");
            profiles.flush().join();
            assertEquals(new ProfileStore.Profile("小石頭", "Frostfox"), profiles.get(scout));
            assertTrue(route(registry, owner, "resetname 小石頭", session).contains("Saving"));
            profiles.flush().join();
            route(registry, owner, "join MB-Scout", session);
            assertThrows(IllegalArgumentException.class, () -> registry.rename(friend, scout, "Hijacked"));
            assertEquals(List.of(FixedActions.SessionAction.STATUS, FixedActions.SessionAction.JOIN,
                    FixedActions.SessionAction.LEAVE, FixedActions.SessionAction.JOIN), observed);
        }
        try (var profiles = ProfileStore.open(world)) {
            assertEquals(List.of(scout), registry(profiles).resolve(owner, "MB-Scout"));
            assertEquals(new ProfileStore.Profile(null, "Frostfox"), profiles.get(scout));
        }
    }

    @Test void skinOrdersAreLocalAndOwnerOnly() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            var routed = new ArrayList<String>();
            java.util.function.BiFunction<UUID, String, String> run = (user, tail) ->
                    FixedRoute.route(registry, user, tail, (id, action) -> fail("Unexpected action"),
                            (id, step) -> fail("Unexpected skill"), (id, words) -> {
                                assertEquals(scout, id);
                                routed.add(String.join(" ", words));
                                return "ok";
                            });
            assertEquals("list", Order.parse("bot skin list").setting());
            for (String message : List.of("skin status MB-Scout", "skin set MB-Scout Frostfox", "skin reset MB-Scout")) {
                run.apply(owner, message);
                assertThrows(IllegalArgumentException.class, () -> run.apply(friend, message));
                assertThrows(IllegalArgumentException.class, () -> run.apply(owner, message.replace("MB-Scout", "all")));
            }
            for (var wrong : List.of("skin", "skin set MB-Scout", "skin reset MB-Scout all",
                    "skin set MB-Scout https://example.invalid", "skin set MB-Scout " + "a".repeat(17),
                    "skin set MB-Scout Frostfox please follow me"))
                assertThrows(IllegalArgumentException.class, () -> run.apply(owner, wrong));
            assertEquals(List.of("skin status", "skin set Frostfox", "skin reset"), routed);
        }
    }

    @Test void failedResetIsReportedToTheCallerWithoutPromisingTheDefault() throws Exception {
        var profiles = ProfileStore.open(world);
        var messages = new java.util.concurrent.LinkedBlockingQueue<String>();
        var catalog = SkinCatalog.load(world.resolve("skins.json"));
        try (var skins = new SkinService(profiles, catalog, id -> null, Runnable::run, null, () -> 0)) {
            profiles.save(scout, null, "Copper");
            profiles.flush().join();
            Files.createDirectory(world.resolve("minebot/profiles.json.tmp"));
            var reply = FixedActions.skin(skins, scout, new String[]{"skin", "reset"}, messages::add);
            assertTrue(reply.startsWith("Saving "));
            var failure = messages.poll(3, java.util.concurrent.TimeUnit.SECONDS);
            assertNotNull(failure);
            assertTrue(failure.contains("could not be saved"));
            assertFalse(failure.contains("profiles.json"));
        } finally {
            assertThrows(java.util.concurrent.CompletionException.class, profiles::close);
        }
    }

    @Test void synchronousWriteFailureFollowsTheAcceptanceMessage() {
        var messages = new ArrayList<String>();
        var failed = java.util.concurrent.CompletableFuture.<Void>failedFuture(new IOException("private"));
        FixedActions.respond(report -> {
            FixedActions.reportFailure(failed, report);
            return "Saving profile.";
        }, messages::add, messages::add);
        assertEquals(2, messages.size());
        assertEquals("Saving profile.", messages.getFirst());
        assertTrue(messages.getLast().contains("could not be saved"));
        assertFalse(messages.getLast().contains("private"));
    }

    @Test void renameFailureReachesTheCallerWithoutExposingTheProfile() throws Exception {
        var profiles = ProfileStore.open(world);
        var messages = new java.util.concurrent.LinkedBlockingQueue<String>();
        try {
            var registry = registry(profiles);
            Files.createDirectory(world.resolve("minebot/profiles.json.tmp"));
            String reply = FixedRoute.route(registry, owner, "rename MB-Scout NewScout",
                    (id, action) -> fail(), (id, step) -> fail(), (id, words) -> fail(), messages::add);
            assertTrue(!reply.contains("NewScout") && reply.contains("Saving"), reply);
            var failure = messages.poll(3, java.util.concurrent.TimeUnit.SECONDS);
            assertNotNull(failure);
            assertTrue(failure.contains("could not be saved"));
            assertFalse(failure.contains("profiles.json"));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "NewScout"));
        } finally {
            assertThrows(java.util.concurrent.CompletionException.class, profiles::close);
        }
    }

}
