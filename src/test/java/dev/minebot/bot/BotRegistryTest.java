package dev.minebot.bot;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class BotRegistryTest {
    @TempDir Path root;
    final UUID owner = uuid(1);
    final UUID friend = uuid(2);
    final BotId scout = new BotId(uuid(11));
    final BotId nova = new BotId(uuid(12));

    static UUID uuid(int n) { return new UUID(0, n); }

    String row(int id, UUID ownerId, int body, String name) {
        return """
            {"world":"fixture","id":"%s","owner":"%s","body":"%s","name":"%s",
             "camp":{"dimension":"minecraft:overworld","x":0,"y":72,"z":-5}}
            """.formatted(uuid(id), ownerId, uuid(body), name);
    }

    Path config(String... rows) throws IOException {
        return Files.writeString(root.resolve("bots.json"), "{\"bots\":[" + String.join(",", rows) + "]}");
    }

    BotRegistry.IdentityGuard guard = (binding, alias) ->
        binding.name().equalsIgnoreCase("RealPlayer") || alias.equalsIgnoreCase("RealPlayer")
            || binding.body().equals(uuid(99)) ? BotRegistry.Verdict.CONFLICT
            : binding.name().equals("Unknown") ? BotRegistry.Verdict.UNKNOWN : BotRegistry.Verdict.VERIFIED;

    @Test void dedicatedRegistryCannotUseLocalControls() throws IOException {
        Path file = config(row(11, owner, 21, "Scout"));
        try (var store = ProfileStore.open(root)) {
            var registry = BotRegistry.load(file, "fixture", store, guard);
            assertTrue(registry.localRoster(owner).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> registry.addLocal(owner));
            assertThrows(IllegalArgumentException.class, () -> registry.renameLocal(owner, scout, "Other"));
            assertEquals(List.of(scout), registry.resolve(owner, "Scout"));
        }
    }

    @Test void removedOrReassignedStaticBodyKeepsItsOriginalOwnerAndSlot() throws IOException {
        var original = row(11, owner, 21, "Scout");
        var second = row(12, owner, 22, "Nova");
        Path file = config(original, second);
        try (var store = ProfileStore.open(root)) {
            var registry = BotRegistry.load(file, "fixture", store, guard);
            assertTrue(registry.canCreate(owner));
            assertFalse(registry.canCreate(friend));
            registry.renameAsync(owner, scout, "Sky").toCompletableFuture().join();
        }
        for (String changed : List.of("[]", row(11, friend, 21, "Scout"), row(20, friend, 21, "Stolen"))) {
            config(changed, second);
            try (var store = ProfileStore.open(root)) {
                var registry = BotRegistry.load(file, "fixture", store, guard);
                assertTrue(registry.reserves(uuid(21)));
                assertEquals(List.of(scout, nova), registry.roster(owner));
                assertTrue(registry.roster(friend).isEmpty());
                assertThrows(IllegalArgumentException.class, () -> registry.binding(owner, scout));
                assertThrows(IllegalArgumentException.class, () -> registry.resolve(friend, "all"));
                assertTrue(registry.frozen(owner, nova));
            }
        }
        try (var store = ProfileStore.open(root)) {
            var registry = BotRegistry.load(config(second, original), "fixture", store, guard);
            assertEquals(List.of(scout, nova), registry.resolve(owner, "all"));
            assertEquals("Sky", registry.displayName(owner, scout));
            assertFalse(registry.frozen(owner, scout));
        }
    }

    @Test void explicitCreationAndLimitPermissionsAreIndependentAndRecheckedBeforeCommit() throws Exception {
        String template = """
                {"bots":[%s],"creators":[%s],"limitAdministrators":["%s"]}
                """;
        String staticBot = row(11, owner, 21, "Scout");
        String grants = template.formatted(staticBot, "\"" + friend + "\"", owner);
        Path file = Files.writeString(root.resolve("bots.json"), grants);
        try (var store = ProfileStore.open(root)) {
            var registry = BotRegistry.load(file, "fixture", store, guard);
            assertTrue(registry.limitAdministrator(owner));
            assertFalse(registry.limitAdministrator(friend));
            assertFalse(registry.canCreate(owner));
            assertTrue(registry.canCreate(friend));
            assertThrows(IllegalArgumentException.class, () -> registry.create(owner, "Denied"));
            assertThrows(IllegalArgumentException.class, () -> registry.create(friend, "Scout"));
            var gate = new java.util.concurrent.CompletableFuture<Void>();
            var field = ProfileStore.class.getDeclaredField("writer");
            field.setAccessible(true);
            ((java.util.concurrent.Executor) field.get(store)).execute(gate::join);
            java.util.concurrent.CompletableFuture<BotId> adding;
            try {
                adding = registry.create(friend, "River").toCompletableFuture();
                Files.writeString(file, template.formatted(staticBot, "", owner));
            } finally {
                gate.complete(null);
            }
            assertThrows(CompletionException.class, adding::join);
            assertTrue(registry.roster(friend).isEmpty());
            Files.writeString(file, grants);
            var river = registry.create(friend, "River").toCompletableFuture().join();
            assertTrue(BotRegistry.atOwner(registry.binding(friend, river)));
            assertFalse(BotRegistry.local(registry.binding(friend, river)));
            registry.renameAsync(friend, river, "Brook").toCompletableFuture().join();
            assertThrows(IllegalArgumentException.class, () -> registry.rename(owner, scout, "River"));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "Brook"));
        }
        Files.writeString(file, template.formatted(staticBot, "", owner));
        try (var store = ProfileStore.open(root)) {
            var registry = BotRegistry.load(file, "fixture", store, guard);
            assertFalse(registry.canCreate(friend));
            assertEquals(1, registry.resolve(friend, "Brook").size());
            registry.setLimit(friend, 2).toCompletableFuture().join();
            assertThrows(IllegalArgumentException.class, () -> registry.create(friend, "No"));
            assertEquals(List.of(scout), registry.resolve(owner, "Scout"));
        }
    }

    @Test void overfullStaticMigrationQuarantinesOnlyAffectedOwnerWithoutTruncatingConfig() throws IOException {
        var rows = new ArrayList<String>();
        for (int i = 0; i < 256; i++) rows.add(row(1000 + i, owner, 2000 + i, "Bot" + i));
        rows.add(row(12, friend, 22, "Nova"));
        var file = config(rows.toArray(String[]::new));
        var before = Files.readAllBytes(file);
        try (var store = ProfileStore.open(root)) {
            var registry = BotRegistry.load(file, "fixture", store, guard);
            assertFalse(registry.canCreate(owner));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "all"));
            assertEquals(List.of(nova), registry.resolve(friend, "Nova"));
        }
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test void malformedOwnerClaimCannotFreeARegistrationSlot() throws IOException {
        var broken = row(11, owner, 21, "Scout").replace(uuid(11).toString(), "malformed");
        var file = Files.writeString(root.resolve("bots.json"),
                "{\"creators\":[\"" + owner + "\"],\"bots\":[" + broken + "]}");
        try (var store = ProfileStore.open(root)) {
            var registry = BotRegistry.load(file, "fixture", store, guard);
            assertTrue(registry.reserves(uuid(21)));
            assertFalse(registry.canCreate(owner));
            assertThrows(IllegalArgumentException.class, () -> registry.create(owner, "Duplicate"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"malformed", "unverified", "collision"})
    void firstImportCannotPromoteLaterRowsAroundAnUnresolvedIdentity(String problem) throws IOException {
        var first = row(11, owner, 21, "Scout");
        var next = row(12, owner, 22, "Nova");
        var guest = row(13, friend, 23, "Guest");
        var broken = switch (problem) {
            case "malformed" -> first.replace(uuid(11).toString(), "bad-id");
            case "unverified" -> row(11, owner, 21, "Unknown");
            default -> first + "," + row(14, owner, 21, "Duplicate");
        };
        try (var store = ProfileStore.open(root)) {
            var registry = BotRegistry.load(config(broken, next, guest), "fixture", store, guard);
            assertTrue(registry.frozen(owner, nova));
            assertFalse(registry.canCreate(owner));
            assertTrue(registry.registrations().stream().noneMatch(b -> b.owner().equals(owner)));
            assertEquals(List.of(new BotId(uuid(13))), registry.roster(friend));
            assertFalse(registry.frozen(friend, new BotId(uuid(13))));
            registry.setLimit(friend, 3).toCompletableFuture().join();
        }
        try (var store = ProfileStore.open(root)) {
            var registry = BotRegistry.load(config(first, next, guest), "fixture", store, guard);
            assertEquals(List.of(scout, nova), registry.roster(owner));
            assertFalse(registry.frozen(owner, scout));
            assertTrue(registry.frozen(owner, nova));
            assertEquals(3, registry.limit(friend));
        }
    }

    @Test void concurrentOwnersAndCancelledReservationsDoNotStealSlotsOrAliases() throws Exception {
        var file = Files.writeString(root.resolve("bots.json"),
                "{\"creators\":[\"" + owner + "\",\"" + friend + "\"],\"bots\":[]}");
        try (var store = ProfileStore.open(root)) {
            var registry = BotRegistry.load(file, "fixture", store, guard);
            var gate = new java.util.concurrent.CompletableFuture<Void>();
            var field = ProfileStore.class.getDeclaredField("writer");
            field.setAccessible(true);
            ((java.util.concurrent.Executor) field.get(store)).execute(gate::join);
            java.util.concurrent.CompletableFuture<BotId> first;
            java.util.concurrent.CompletableFuture<BotId> second;
            try {
                first = registry.create(owner, "Atlas").toCompletableFuture();
                assertThrows(IllegalArgumentException.class, () -> registry.create(friend, "Ａｔｌａｓ"));
                second = registry.create(friend, "Luna").toCompletableFuture();
                registry.cancelCreation(owner);
            } finally {
                gate.complete(null);
            }
            assertThrows(CompletionException.class, first::join);
            assertEquals(List.of(second.join()), registry.roster(friend));
            assertTrue(registry.roster(owner).isEmpty());
            registry.create(owner, "Atlas").toCompletableFuture().join();
            assertThrows(IllegalArgumentException.class, () -> registry.create(owner, "Second"));
        }
        try (var store = ProfileStore.open(root)) {
            var registry = BotRegistry.load(file, "fixture", store, guard);
            assertEquals(1, registry.resolve(owner, "Atlas").size());
            assertEquals(1, registry.resolve(friend, "Luna").size());
        }
    }

    @Test void malformedQuotaCannotBeRoundedOrOverwrittenByAnotherCommit() throws IOException {
        var file = config(row(11, owner, 21, "Scout"));
        var state = root.resolve("minebot/membership.json");
        try (var store = ProfileStore.open(root)) {
            var registry = BotRegistry.load(file, "fixture", store, guard);
            registry.setLimit(owner, 2).toCompletableFuture().join();
            var corrupt = Files.readString(state).replace("\"" + owner + "\":2", "\"" + owner + "\":2.0000000000000000001");
            Files.writeString(state, corrupt);
            assertThrows(CompletionException.class, () -> registry.setLimit(friend, 3).toCompletableFuture().join());
            assertEquals(corrupt, Files.readString(state));
        }
        try (var store = ProfileStore.open(root)) {
            assertThrows(IOException.class, () -> BotRegistry.load(file, "fixture", store, guard));
        }
    }

    @Test void rejectIdentityCollision() throws Exception {
        Path file = config(row(11, owner, 21, "Scout"), row(12, owner, 22, "RealPlayer"),
            row(13, owner, 23, "Copy"), row(14, friend, 23, "Twin"), row(15, owner, 25, "ALL"),
            row(16, owner, 26, "Nova"), row(17, friend, 27, "nOvA"), row(18, owner, 99, "BodyClash"),
            row(19, owner, 29, "Unknown"), row(30, owner, 31, "CrossRole"), row(31, owner, 32, "CrossId"),
            row(33, owner, 34, "SharedId"), row(33, friend, 35, "SameId"), row(36, owner, 2, "OwnerClash"),
            row(37, owner, 38, "Elsewhere").replace("\"fixture\"", "\"other\""));
        try (var store = ProfileStore.open(root)) {
            var registry = BotRegistry.load(file, "fixture", store, guard);
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "RealPlayer"));
            for (String name : List.of("Copy","Twin","Nova","BodyClash","Unknown","CrossRole","CrossId",
                                       "SharedId","SameId","OwnerClash","Elsewhere")) {
                assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, name), name);
                assertThrows(IllegalArgumentException.class, () -> registry.resolve(friend, name), name);
            }
            assertEquals(List.of(scout), registry.resolve(owner, "ALL"));
            assertEquals(List.of(scout), registry.resolve(owner, "sCoUt"));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(friend, "Scout"));
            assertEquals(-5, registry.binding(owner, scout).camp().z());
        }
    }

    @Test void sameNameSharesItsOwnWriteEvenWithAnotherCompanionQueued() throws Exception {
        Path file = config(row(11, owner, 21, "Scout"), row(12, owner, 22, "Nova"));
        var store = ProfileStore.open(root);
        var gate = new java.util.concurrent.CompletableFuture<Void>();
        try {
            var registry = BotRegistry.load(file, "fixture", store, guard);
            registry.renameAsync(owner, scout, "First").toCompletableFuture().join();
            var field = ProfileStore.class.getDeclaredField("writer");
            field.setAccessible(true);
            ((java.util.concurrent.Executor) field.get(store)).execute(gate::join);
            Files.createDirectory(root.resolve("minebot/profiles.json.tmp"));
            var other = registry.renameAsync(owner, nova, "Second").toCompletableFuture();
            var unchanged = registry.renameAsync(owner, scout, "First").toCompletableFuture();
            assertTrue(unchanged.isDone(), "An unchanged, saved nickname must not wait for Nova");
            unchanged.resultNow();
            var reset = registry.renameAsync(owner, scout, null).toCompletableFuture();
            var again = registry.renameAsync(owner, scout, null).toCompletableFuture();
            assertEquals(List.of(scout, nova), registry.resolve(owner, "First,Nova"));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "Scout"));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "Second"));
            assertFalse(reset.isDone());
            assertFalse(again.isDone());
            assertFalse(other.isDone());
            gate.complete(null);
            assertThrows(CompletionException.class, reset::join);
            assertThrows(CompletionException.class, again::join);
            assertThrows(CompletionException.class, other::join);
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "all"));
        } finally {
            gate.complete(null);
            assertThrows(CompletionException.class, store::close);
        }
        try (var recovered = ProfileStore.open(root)) {
            assertEquals("First", recovered.get(scout).alias());
            assertNull(recovered.get(nova).alias());
        }
    }

    @Test void aliasesSelectOnlyCurrentOwnedBodiesAndSurviveRestart() throws Exception {
        Path file = config(row(11, owner, 21, "Scout"), row(12, owner, 22, "Nova"), row(13, friend, 23, "GuestBot"));
        try (var store = ProfileStore.open(root)) {
            var registry = BotRegistry.load(file, "fixture", store, guard);
            for (String bad : List.of("ＡＬＬ","a b","a，b","a｛b","a}","NOVA","GuestBot","RealPlayer","")) {
                assertThrows(IllegalArgumentException.class, () -> registry.save(owner, scout, bad, null), bad);
            }
            assertThrows(IllegalArgumentException.class, () -> registry.save(friend, scout, "Taken", null));
            registry.save(owner, scout, "小星", "TestSkin");
            registry.save(owner, nova, "月亮", null);
            store.flush().join();
            assertEquals(List.of(nova, scout), registry.resolve(owner, "月亮,小星,月亮"));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "Scout"));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "小星,GuestBot"));
            assertThrows(IllegalArgumentException.class, () -> registry.save(owner, nova, "scout", null));
            assertThrows(IllegalArgumentException.class, () -> registry.save(owner, nova, "小星", null));
            store.flush().join();
        }
        var profiles = JsonParser.parseString(Files.readString(root.resolve("minebot/profiles.json")))
            .getAsJsonObject().getAsJsonArray("profiles");
        assertEquals(Set.of("id","alias","skin"), profiles.get(0).getAsJsonObject().keySet());
        try (var store = ProfileStore.open(root)) {
            var registry = BotRegistry.load(file, "fixture", store, guard);
            assertEquals(List.of(scout), registry.resolve(owner, "小星"));
            assertEquals(uuid(21), registry.binding(owner, scout).body());
            assertEquals("TestSkin", store.get(scout).skin());
            registry.save(owner, scout, null, null);
            store.flush().join();
            assertEquals(List.of(scout), registry.resolve(owner, "Scout"));
        }
    }

    @Test void corruptAndDuplicateRowsStayDisabledWhenHealthyRoleSaves() throws Exception {
        Path file = config(row(11, owner, 21, "Scout"), row(12, owner, 22, "Nova"), row(13, owner, 23, "Guide"));
        var dir = Files.createDirectories(root.resolve("minebot"));
        Files.writeString(dir.resolve("profiles.json"), """
            {"profiles":[{"id":"%s","alias":{}},{"id":"%s","alias":"one"},{"id":"%s","alias":"two"}]}
            """.formatted(scout.value(), nova.value(), nova.value()));
        for (int i = 0; i < 2; i++) {
            try (var store = ProfileStore.open(root)) {
                var registry = BotRegistry.load(file, "fixture", store, guard);
                assertEquals(List.of(new BotId(uuid(13))), registry.resolve(owner, "all"));
                registry.save(owner, new BotId(uuid(13)), "Saved", null);
            }
        }
    }

    @Test void corruptedSkinStillReservesItsValidAliasAfterUnrelatedSave() throws Exception {
        Path file = config(row(11, owner, 21, "Scout"), row(12, owner, 22, "Nova"), row(13, owner, 23, "Third"));
        var dir = Files.createDirectories(root.resolve("minebot"));
        Files.writeString(dir.resolve("profiles.json"), """
            {"profiles":[{"id":"%s","alias":"Guide","skin":{}},{"id":"%s","alias":"gUiDe"}]}
            """.formatted(scout.value(), nova.value()));
        var third = new BotId(uuid(13));
        for (int load = 0; load < 2; load++) {
            try (var store = ProfileStore.open(root)) {
                var registry = BotRegistry.load(file, "fixture", store, guard);
                assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "Guide"));
                assertEquals(List.of(third), registry.resolve(owner, "all"));
                if (load == 0) registry.save(owner, third, "Beacon", null);
                else assertEquals(List.of(third), registry.resolve(owner, "Beacon"));
            }
        }
    }

    @Test void failedReplacementKeepsLastCompleteFileAndStaleTempIsIgnored() throws Exception {
        Path tmp = root.resolve("minebot/profiles.json.tmp");
        var store = ProfileStore.open(root);
        try {
            store.save(scout, "First", null);
            store.save(scout, "Complete", null);
            store.flush().join();
            Files.createDirectory(tmp);
            store.save(scout, "Interrupted", null);
            assertThrows(CompletionException.class, () -> store.flush().join());
        } finally {
            assertThrows(CompletionException.class, store::close);
        }
        Files.delete(tmp);
        Files.writeString(tmp, "{");
        try (var recovered = ProfileStore.open(root)) {
            assertEquals("Complete", recovered.get(scout).alias());
            recovered.save(scout, "Recovered", null);
        }
        try (var recovered = ProfileStore.open(root)) {
            assertEquals("Recovered", recovered.get(scout).alias());
        }
        assertEquals("{", Files.readString(tmp), "recovery must leave an unrelated stale temp untouched");
    }

    @Test void writeFailurePreservesUncheckedIOExceptionForGetJoinAndClose() throws Exception {
        var store = ProfileStore.open(root);
        Files.createDirectory(root.resolve("minebot/profiles.json.tmp"));
        store.save(scout, "Interrupted", null);
        var flushed = store.flush();
        var closed = assertThrows(CompletionException.class, store::close);
        var get = assertThrows(java.util.concurrent.ExecutionException.class, flushed::get);
        var join = assertThrows(CompletionException.class, flushed::join);
        for (var failure : List.of(get, join, closed)) {
            var cause = assertInstanceOf(java.io.UncheckedIOException.class, failure.getCause());
            assertInstanceOf(IOException.class, cause.getCause());
        }
        assertTrue(store.reportedWriteFailure(closed));
        assertFalse(store.reportedWriteFailure(new java.io.UncheckedIOException(new IOException("lock close"))));
    }

    @Test void unreadableDocumentNeverBecomesAnEmptyStore() throws IOException {
        Path file = Files.createDirectories(root.resolve("minebot")).resolve("profiles.json");
        Files.writeString(file, "{");
        assertThrows(IOException.class, () -> ProfileStore.open(root));
        assertEquals("{", Files.readString(file));
    }

    @Test void secondWriterCannotReplaceActiveWorldProfiles() throws IOException {
        try (var active = ProfileStore.open(root)) {
            assertThrows(IOException.class, () -> ProfileStore.open(root));
            active.save(scout, "Original", null);
        }
        try (var next = ProfileStore.open(root)) {
            assertEquals("Original", next.get(scout).alias());
        }
    }

    @Test void startupRejectionRequiresReloadAndNewConflictsBlockPreviouslyVerifiedRoles() throws IOException {
        Path file = config(row(11, owner, 21, "MB-Fixture"), row(12, owner, 22, "MB-Other"));
        var deniedBodies = new HashSet<>(List.of(uuid(22)));
        BotRegistry.IdentityGuard authority = (binding, alias) -> deniedBodies.contains(binding.body())
                ? BotRegistry.Verdict.UNKNOWN : BotRegistry.Verdict.VERIFIED;
        try (var store = ProfileStore.open(root)) {
            var registry = BotRegistry.load(file, "fixture", store, authority);
            deniedBodies.clear();
            assertThrows(IllegalArgumentException.class, () -> registry.binding(owner, nova));
            registry.save(owner, scout, "MineBot", null);
            store.flush().join();
            assertEquals(List.of(scout), registry.resolve(owner, "MineBot"));
            deniedBodies.add(uuid(21));
            assertThrows(IllegalArgumentException.class, () -> registry.binding(owner, scout));
            var reloaded = BotRegistry.load(file, "fixture", store, authority);
            assertEquals(List.of(nova), reloaded.resolve(owner, "all"));
        }
    }
}
