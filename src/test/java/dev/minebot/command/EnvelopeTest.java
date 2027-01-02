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

class EnvelopeTest {
    @TempDir Path world;
    final UUID owner = new UUID(0, 1);
    final UUID friend = new UUID(0, 2);
    final BotId scout = new BotId(new UUID(0, 11));
    final BotId nova = new BotId(new UUID(0, 12));

    private static String route(BotRegistry registry, UUID owner, String tail,
                                java.util.function.BiFunction<BotId, AiCommand.SessionAction, String> session) {
        return LegacyRoute.route(registry, owner, tail, session, (id, step) -> fail("Unexpected skill " + step),
                (id, words) -> fail("Unexpected skin"));
    }

    @Test void onlyExactBoundMiningOrdersCanDispatch() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            var received = new ArrayList<Step>();
            for (int count = 1; count <= 8; count++) {
                var tail = "MB-Scout {mine iron " + count + "}";
                LegacyRoute.route(registry, owner, tail, (id, action) -> fail("Unexpected action"), (id, step) -> {
                    assertEquals(List.of(scout), id);
                    received.add(step);
                    return "ok";
                }, (id, words) -> fail("Unexpected skin"));
                assertEquals(new Step("mine_iron", "pointed", count), received.getLast());
                assertThrows(IllegalArgumentException.class, () -> route(registry, friend, tail,
                        (id, action) -> fail("Unauthorized mining")));
            }
            assertEquals(8, received.size());
            for (var text : List.of("mine iron 0", "mine iron 01", "mine gold 1", "mine iron 1 now"))
                assertThrows(IllegalArgumentException.class, () -> route(registry, owner, "MB-Scout {" + text + "}",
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
            route(registry, owner, "MB-Scout {rename Atlas!}", (id, action) -> fail());
        }
        try (var profiles = ProfileStore.open(world)) {
            var registry = BotRegistry.load(config, "fixture", profiles, (b, name) -> BotRegistry.Verdict.VERIFIED);
            assertEquals(List.of(scout, nova), registry.resolve(owner, "all"));
            assertEquals(List.of(scout), registry.resolve(owner, "Atlas!"));
            assertEquals(List.of(nova), registry.resolve(owner, "Nova"));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(friend, "Atlas!"));
            route(registry, owner, "Atlas! {resetname}", (id, action) -> fail());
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
            for (var tail : List.of("Scout {}", "{join}", "MB-Scout {leave}", "Missing {join}",
                    "Scout,MB-Nova {leave}", "Scout,Missing {rename New}", "Scout {leave",
                    "Scout leave}", "Scout {leave} x", "Scout {{join}}", "Scout {rename}",
                    "Scout {join extra}", "Scout {mine iron 9}", "Scout {bridge 0}",
                    "Scout {mine iron 2 extra}", "Scout {skin set}", "Scout {bridge 3\n}",
                    "Hey Scout, leave", "Scout {rename ＡＬＬ}", "Scout {rename MB-Nova}")) {
                assertThrows(IllegalArgumentException.class, () -> route(registry, owner,
                        tail, (id, action) -> fail("Session action for " + tail)), tail);
            }
            assertThrows(IllegalArgumentException.class, () -> route(registry, friend,
                    "Scout {status}", (id, action) -> fail("Leaked status")));
            assertEquals(before, profiles.get(scout));
            assertEquals(List.of(scout), registry.resolve(owner, "Scout"));
        }
    }

    @Test void unavailableSkillsAndFreeTextRemainDistinct() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            for (var message : List.of("bridge 0", "mine iron 9")) {
                var invalid = assertThrows(IllegalArgumentException.class, () -> route(
                        registry, owner, "MB-Scout {" + message + "}", (id, action) -> fail("Unexpected action")));
                assertTrue(invalid.getMessage().contains(message.startsWith("bridge") ? "1..5" : "1..8"));
            }
            for (var message : List.of("Don't stop", "Stop after mining")) {
                assertEquals(message, Envelope.parse("MB-Scout {" + message + "}").message());
                var unavailable = assertThrows(IllegalArgumentException.class, () -> route(
                        registry, owner, "MB-Scout {" + message + "}", (id, action) -> fail("Unexpected action")));
                assertTrue(unavailable.getMessage().contains("/minebot talk "), message);
                assertFalse(unavailable.getMessage().contains(message));
            }
            for (var message : List.of("Why did you stop?", "Mine three blocks from this iron vein, then come back.",
                    "mine three blocks from this iron vein, then come back.", "follow me", "Please follow me.")) {
                var hint = assertThrows(IllegalArgumentException.class, () -> LegacyRoute.route(registry, owner,
                        "MB-Scout {" + message + "}", (id, action) -> fail("Unexpected action"),
                        (id, step) -> fail("Unexpected skill"), (id, words) -> fail("Unexpected skin")));
                assertTrue(hint.getMessage().contains("/minebot talk "));
                assertFalse(hint.getMessage().contains(message));
                assertFalse(hint.getMessage().contains("MB-Scout"));
            }
        }
    }

    @Test void bridgeAndConfirmAreLocalAndOwnerOnly() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            var observed = new ArrayList<Step>();
            for (String command : List.of("bridge 1", "bridge 2", "bridge 3", "bridge 4", "bridge 5", "confirm")) {
                String tail = "MB-Scout {" + command + "}";
                LegacyRoute.route(registry, owner, tail, (id, action) -> fail("Unexpected action"), (id, step) -> {
                    assertEquals(List.of(scout), id);
                    observed.add(step);
                    return "accepted";
                }, (id, words) -> fail("Unexpected skin"));
                assertThrows(IllegalArgumentException.class, () -> LegacyRoute.route(registry, friend, tail,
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
                String tail = "MB-Scout {" + verb + "}";
                route(registry, owner, tail, (id, action) -> {
                    assertEquals(scout, id);
                    observed.add(action.name());
                    return "online";
                });
                assertThrows(IllegalArgumentException.class, () -> route(
                        registry, friend, tail, (id, action) -> fail("Wrong owner")));
                assertThrows(IllegalArgumentException.class, () -> route(
                        registry, owner, "MB-Scout {" + verb + " now}", (id, action) -> fail("Extra words")));
            }
            assertEquals(List.of("FOLLOW", "RETURN", "RETREAT"), observed);
        }
    }

    @Test void onlyBoundOwnerCanRequestExplicitLocalResume() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            for (String invalid : List.of("all {resume}", "MB-Scout {resume now}", "MB-Scout {yes}"))
                assertThrows(IllegalArgumentException.class, () -> route(
                        registry, owner, invalid, (id, action) -> fail("Unexpected action")));
            assertThrows(IllegalArgumentException.class, () -> route(
                    registry, friend, "MB-Scout {resume}", (id, action) -> fail("Wrong owner")));
            var observed = new ArrayList<String>();
            route(registry, owner, "MB-Scout {resume}", (id, action) -> {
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
                        owner, "MB-Scout {attack " + target + "}", (id, action) -> fail("Attack changed a task")));
                assertTrue(rejected.getMessage().contains("attack"));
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
            route(registry, owner, "all {stop}", (id, action) -> {
                assertEquals(AiCommand.SessionAction.STOP, action);
                stopped.add(id);
                return "stopped";
            });
            assertEquals(List.of(scout, second), stopped);
            for (String tail : List.of("all {resume}", "all {confirm}", "all {skin list}",
                    "MB-Scout,MB-Other {resetname}", "MB-Scout,MB-Scout {rename New}",
                    "MB-Scout,MB-Nova {stop}", "MB-Scout,,MB-Other {stop}", "MB-Other, {follow}")) {
                assertThrows(IllegalArgumentException.class, () -> route(
                        registry, owner, tail, (id, action) -> fail("Unexpected action for " + tail)));
            }
            for (var verb : List.of("wait", "follow", "return", "retreat", "stop", "status", "leave", "join")) {
                var actions = new ArrayList<BotId>();
                route(registry, owner, "MB-Other,MB-Scout,mb-other {" + verb + "}", (id, action) -> {
                    assertEquals(verb, action.name().toLowerCase(java.util.Locale.ROOT));
                    actions.add(id);
                    return "ok";
                });
                assertEquals(List.of(second, scout), actions);
            }
            var denial = assertThrows(IllegalArgumentException.class, () -> route(
                    registry, owner, "all {follow}", (id, action) -> { throw new IllegalArgumentException("Offline"); }));
            assertTrue(denial.getMessage().contains("MB-Scout") && denial.getMessage().contains("MB-Other"));
            var waited = new ArrayList<BotId>();
            route(registry, owner, "all {wait}", (id, action) -> {
                assertEquals(AiCommand.SessionAction.WAIT, action);
                waited.add(id);
                return "waiting";
            });
            assertEquals(List.of(scout, second), waited);
            var receipt = route(registry, owner, "MB-Scout,MB-Other {stop}", (id, action) -> {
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
            java.util.function.BiFunction<BotId, AiCommand.SessionAction, String> session = (id, action) -> {
                switch (action) {
                    case STOP -> slot.stop();
                    case WAIT -> slot.waitHere();
                    case STATUS -> { }
                    default -> fail("Unexpected session change");
                }
                return slot.status();
            };
            var pending = slot.begin(UUID.randomUUID());
            route(registry, owner, "MB-Scout {rename Scout}", session);
            profiles.flush().join();
            assertTrue(route(registry, owner, "Scout {status}", session).contains("pending"));
            for (String tail : List.of("Scout {bridge 0}", "Scout {mine iron 9}", "Scout {stop after mining}",
                    "Scout {Don't stop}", "MB-Scout {stop}", "Scout {wait now}", "Scout {stop")) {
                assertThrows(IllegalArgumentException.class, () -> route(registry, owner, tail, session));
            }
            assertThrows(IllegalArgumentException.class, () -> route(registry, friend, "Scout {stop}", session));
            assertEquals(pending, slot.pending().orElseThrow());
            var plan = List.of(new Step("follow", "owner", 0));
            assertTrue(slot.accept(pending, plan));
            assertTrue(route(registry, owner, "Scout {wait}", session).contains("waiting"));
            assertTrue(slot.plan().isEmpty());
            var late = slot.begin(UUID.randomUUID());
            assertTrue(route(registry, owner, "Scout {stop}", session).contains("stopped"));
            assertFalse(slot.accept(late, plan));
        }
    }

    @Test void renameResetAndRejoinKeepIdentityAndSkin() throws Exception {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(profiles);
            registry.save(owner, scout, null, "Copper");
            var observed = new ArrayList<AiCommand.SessionAction>();
            java.util.function.BiFunction<BotId, AiCommand.SessionAction, String> session = (id, action) -> {
                assertEquals(scout, id);
                observed.add(action);
                return "offline";
            };
            assertTrue(route(registry, owner, "MB-Scout {rename Scout}", session).contains("Saving"));
            profiles.flush().join();
            route(registry, owner, "Scout {rename MineBot}", session);
            profiles.flush().join();
            assertThrows(IllegalArgumentException.class, () -> route(registry, owner, "Scout {status}", session));
            assertTrue(route(registry, owner, "MineBot {status}", session).contains("offline"));
            route(registry, owner, "MineBot {join}", session);
            route(registry, owner, "MineBot {leave}", session);
            route(registry, owner, "MineBot {rename 小石頭}", session);
            profiles.flush().join();
            assertEquals(new ProfileStore.Profile("小石頭", "Copper"), profiles.get(scout));
            registry.setSkin(owner, scout, "Frostfox");
            profiles.flush().join();
            assertEquals(new ProfileStore.Profile("小石頭", "Frostfox"), profiles.get(scout));
            assertTrue(route(registry, owner, "小石頭 {resetname}", session).contains("Saving"));
            profiles.flush().join();
            route(registry, owner, "MB-Scout {join}", session);
            assertThrows(IllegalArgumentException.class, () -> registry.rename(friend, scout, "Hijacked"));
            assertEquals(List.of(AiCommand.SessionAction.STATUS, AiCommand.SessionAction.JOIN,
                    AiCommand.SessionAction.LEAVE, AiCommand.SessionAction.JOIN), observed);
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
                    LegacyRoute.route(registry, user, tail, (id, action) -> fail("Unexpected action"),
                            (id, step) -> fail("Unexpected skill"), (id, words) -> {
                                assertEquals(scout, id);
                                routed.add(String.join(" ", words));
                                return "ok";
                            });
            var orders = List.of("skin list", "skin status", "skin set Frostfox", "skin reset");
            for (String message : orders) {
                run.apply(owner, "MB-Scout {" + message + "}");
                assertThrows(IllegalArgumentException.class, () -> run.apply(friend, "MB-Scout {" + message + "}"));
                assertThrows(IllegalArgumentException.class, () -> run.apply(owner, "all {" + message + "}"));
            }
            for (var wrong : List.of("skin", "skin set", "skin reset all", "skin set https://example.invalid",
                    "skin set " + "a".repeat(17), "skin set Frostfox please follow me"))
                assertThrows(IllegalArgumentException.class, () -> run.apply(owner, "MB-Scout {" + wrong + "}"));
            assertEquals(orders, routed);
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
            var reply = AiCommand.skin(skins, scout, new String[]{"skin", "reset"}, messages::add);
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
        AiCommand.respond(report -> {
            AiCommand.reportFailure(failed, report);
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
            String reply = LegacyRoute.route(registry, owner, "MB-Scout {rename NewScout}",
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
