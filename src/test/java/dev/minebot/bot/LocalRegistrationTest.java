package dev.minebot.bot;

import dev.minebot.compat.WorldApi;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import net.minecraft.SharedConstants;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class LocalRegistrationTest {
    @TempDir Path world;
    private final UUID owner = UUID.randomUUID();

    @BeforeAll static void detectVersion() {
        SharedConstants.tryDetectVersion();
    }

    private Path open(String name) throws IOException {
        return LocalRegistration.open(world, owner, name);
    }

    private BotRegistry registry(Path file, ProfileStore profiles) throws IOException {
        return BotRegistry.load(file, world.getFileName().toString(), profiles, new BodyIdentity(world));
    }

    private BotRegistry twoSlots(Path file, ProfileStore profiles) throws IOException {
        var registry = registry(file, profiles);
        registry.setLimit(owner, 2).toCompletableFuture().join();
        return registry;
    }

    @Test void registeredJoinReportsIdentityConflictOrUnreadableSaveWithoutAllocatingAgain() throws IOException {
        Path file = open("MineBot");
        byte[] before = Files.readAllBytes(file);
        BotRegistry.Binding first;
        try (var profiles = ProfileStore.open(world)) {
            var identity = new BodyIdentity(world);
            var registry = BotRegistry.load(file, world.getFileName().toString(), profiles, identity);
            first = registry.binding(owner, registry.resolve(owner, "MineBot").getFirst());
            identity.remember(new net.minecraft.server.players.NameAndId(UUID.randomUUID(), "MINEBOT"));
            var conflict = assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "minebot"));
            assertTrue(conflict.getMessage().contains("identity conflict"), conflict.getMessage());
            assertEquals(List.of(first.id()), registry.roster(owner));
            assertFalse(assertThrows(IllegalArgumentException.class, () -> registry.resolve(UUID.randomUUID(), "MineBot"))
                    .getMessage().contains("identity conflict"));
        }
        var marker = file.resolveSibling(first.body() + ".state");
        Files.writeString(marker, "damaged");
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            var damaged = assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "MineBot"));
            assertTrue(damaged.getMessage().contains("saved data"), damaged.getMessage());
            assertEquals(List.of(first.id()), registry.roster(owner));
            assertEquals("damaged", Files.readString(marker));
        }
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    private CompletableFuture<Void> pauseWriter(ProfileStore profiles) throws ReflectiveOperationException {
        var gate = new CompletableFuture<Void>();
        var writer = ProfileStore.class.getDeclaredField("writer");
        writer.setAccessible(true);
        ((java.util.concurrent.Executor) writer.get(profiles)).execute(gate::join);
        return gate;
    }

    @Test void wrongNameDoesNotCreate() {
        for (String name : List.of("MienBot", "MıneBot", "all", "MineBot,MineBot", ""))
            assertThrows(IOException.class, () -> open(name));
        assertThrows(IOException.class, () -> LocalRegistration.open(world, new UUID(0, 0), "MineBot"));
        assertTrue(Files.notExists(world.resolve("minebot")));
    }

    @Test void legacyAddCannotBypassTheDefaultSingleSlot() throws IOException {
        Path file = open("MineBot");
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            assertThrows(IllegalArgumentException.class, () -> registry.addLocal(owner));
            assertEquals(List.of("MineBot"), List.copyOf(registry.localRoster(owner).values()));
        }
    }

    @Test void liveEditsDuringBodyPublicationStillRejectOrphanTemps() throws Exception {
        Path file = open("MineBot");
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            var first = registry.binding(owner, registry.resolve(owner, "MineBot").getFirst());
            var save = new BodySave(world, first);
            try (var staged = save.new StagedMarker()) {
                registry.setLimit(owner, 2).toCompletableFuture().get(5, java.util.concurrent.TimeUnit.SECONDS);
                registry.create(owner, "Nova").toCompletableFuture().get(5, java.util.concurrent.TimeUnit.SECONDS);
                assertThrows(IOException.class, () -> LocalRegistration.prepare(world, owner));
                var orphan = Files.createTempFile(file.getParent(), "body-", ".tmp");
                var blocked = registry.setLimit(owner, 3).toCompletableFuture();
                assertThrows(CompletionException.class, blocked::join);
                assertEquals(2, registry.limit(owner));
                assertTrue(Files.exists(orphan));
                Files.delete(orphan);
            }
        }
        assertEquals(file, open("Nova"));
    }

    @ParameterizedTest
    @ValueSource(strings = {".dat", ".dat_old"})
    void liveLimitScanRechecksKnownPlayerFilesRotatedAfterEnumeration(String suffix) throws IOException {
        Path file = open("MineBot");
        try (var profiles = ProfileStore.open(world)) {
            var registry = twoSlots(file, profiles);
            var nova = registry.create(owner, "Nova").toCompletableFuture().join();
            var binding = registry.binding(owner, nova);
            String folder = WorldApi.directory(LevelResource.PLAYER_DATA_DIR);
            var dir = Files.createDirectories(world.resolve(folder));
            Path data = Files.writeString(dir.resolve(binding.body() + ".dat"), "current");
            Path backup = Files.writeString(dir.resolve(binding.body() + ".dat_old"), "old");
            List<Path> entries;
            try (var paths = Files.list(dir)) {
                entries = paths.sorted().toList();
            }
            Files.delete(backup);
            if (suffix.equals(".dat")) Files.move(data, backup);
            // The directory cursor still holds both names. Finish vanilla's rotation after the first stat.
            Iterable<Path> rotating = () -> entries.stream().map(path -> {
                if (path.equals(backup) && suffix.equals(".dat")) {
                    try {
                        Files.writeString(data, "fresh", java.nio.file.StandardOpenOption.CREATE_NEW);
                    } catch (IOException ex) {
                        throw new UncheckedIOException(ex);
                    }
                }
                return path;
            }).iterator();
            LocalRegistration.checkPlayerEntries(rotating, folder, List.of(binding), true);
            assertEquals(suffix.equals(".dat") ? "fresh" : "current", Files.readString(data));
            registry.resetLimit(owner).toCompletableFuture().join();
            assertEquals(1, registry.limit(owner));
            assertTrue(registry.frozen(owner, nova));
        }
    }

    @Test void rotationDoesNotPermitForeignMissingOrRedirectedEntries() throws IOException {
        var binding = LocalRegistration.create(owner, "Nova");
        String folder = WorldApi.directory(LevelResource.PLAYER_DATA_DIR);
        var dir = Files.createDirectories(world.resolve(folder));
        Path data = dir.resolve(binding.body() + ".dat");
        Path backup = Files.writeString(dir.resolve(binding.body() + ".dat_old"), "previous");
        var known = List.of(binding);
        assertThrows(IOException.class, () -> LocalRegistration.checkPlayerEntries(List.of(data), folder, known, true));
        Files.move(backup, data);
        assertThrows(IOException.class, () -> LocalRegistration.checkPlayerEntries(List.of(backup), folder, known, false));
        assertThrows(IOException.class, () -> LocalRegistration.checkPlayerEntries(List.of(backup), folder, List.of(), true));
        assertThrows(IOException.class, () -> LocalRegistration.checkPlayerEntries(List.of(backup),
                WorldApi.directory(LevelResource.PLAYER_STATS_DIR), known, true));
        var other = dir.resolve(binding.body() + ".other");
        assertThrows(IOException.class, () -> LocalRegistration.checkPlayerEntries(List.of(other), folder, known, true));
        try {
            Files.createSymbolicLink(backup, data);
        } catch (UnsupportedOperationException | FileSystemException noLinkPrivilege) {
            Files.createDirectory(backup);
        }
        assertThrows(IOException.class, () -> LocalRegistration.checkPlayerEntries(List.of(backup), folder, known, true));
        assertEquals("previous", Files.readString(data));
    }

    @Test void emptyHostCanDisableFirstJoinAndLaterChooseANonDefaultName() throws IOException {
        Path file = LocalRegistration.prepare(world, owner);
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            assertTrue(registry.roster(owner).isEmpty());
            assertTrue(registry.canCreate(owner));
            assertFalse(registry.canCreate(UUID.randomUUID()));
            registry.setLimit(owner, 0).toCompletableFuture().join();
            assertThrows(IllegalArgumentException.class, () -> registry.create(owner, "MineBot"));
        }
        assertThrows(IOException.class, () -> open("MineBot"));
        assertThrows(IOException.class, () -> LocalRegistration.prepare(world, UUID.randomUUID()));
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            assertTrue(registry.roster(owner).isEmpty());
            assertEquals(0, registry.limit(owner));
            registry.resetLimit(owner).toCompletableFuture().join();
            var first = registry.create(owner, "stop").toCompletableFuture().join();
            assertEquals(List.of(first), registry.resolve(owner, "stop"));
            assertThrows(IllegalArgumentException.class, () -> registry.create(owner, "Nova"));
        }
        assertEquals(file, open("stop"));
        assertThrows(IOException.class, () -> open("MineBot"));
    }

    @Test void pendingSlotIsExclusiveAndInvalidatedByAConcurrentReduction() throws Exception {
        Path file = open("MineBot");
        try (var profiles = ProfileStore.open(world)) {
            var registry = twoSlots(file, profiles);
            var gate = pauseWriter(profiles);
            CompletableFuture<BotId> adding;
            CompletableFuture<Void> lowering;
            try {
                adding = registry.create(owner, "Atlas").toCompletableFuture();
                assertThrows(IllegalArgumentException.class, () -> registry.create(owner, "River"));
                lowering = registry.setLimit(owner, 1).toCompletableFuture();
                assertThrows(IllegalArgumentException.class, () -> registry.create(owner, "Echo"));
            } finally {
                gate.complete(null);
            }
            assertThrows(CompletionException.class, adding::join);
            lowering.join();
            assertEquals(List.of("MineBot"), List.copyOf(registry.localRoster(owner).values()));
        }
        assertThrows(IOException.class, () -> open("Atlas"));
        try (var profiles = ProfileStore.open(world)) {
            var registry = twoSlots(file, profiles);
            registry.create(owner, "Atlas").toCompletableFuture().join();
            assertEquals(List.of("MineBot", "Atlas"), List.copyOf(registry.localRoster(owner).values()));
        }
    }

    @Test void legacyPairMigrationPinsOrderAndKeepsMetadataAndBody() throws IOException {
        Path file = open("MineBot");
        var first = loggedOut(file);
        var marker = file.resolveSibling(first.body() + ".state");
        var original = Files.readAllBytes(marker);
        var second = new BotId(UUID.fromString("12345678-abcd-4eee-8abc-111111111111"));
        Files.writeString(file, """
            {"schema":1,"game":"%s","dataVersion":%d,"bots":[
            {"world":"%s","owner":"%s","id":"%s","body":"%s","name":"%s","camp":"@owner"},
            {"world":"%s","owner":"%s","id":"%s","body":"12345678-abcd-8eee-8abc-111111111111",
            "name":"MB-12345678abcd4","camp":"@owner","default":"Nova"}]}
            """.formatted(SharedConstants.getCurrentVersion().id(), SharedConstants.getCurrentVersion().dataVersion().version(),
                    world.getFileName(), owner, first.id().value(), first.body(), first.name(),
                    world.getFileName(), owner, second.value()));
        var metadata = file.resolveSibling("profiles.json");
        Files.writeString(metadata, """
             {"profiles":[{"id":"%s","alias":"Atlas","skin":"Copper"},{"id":"%s","alias":"Luna","skin":null}]}
             """.formatted(first.id().value(), second.value()));
        var before = Files.readAllBytes(metadata);
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(open("Atlas"), profiles);
            assertEquals(List.of(first.id(), second), registry.roster(owner));
            assertTrue(registry.frozen(owner, second));
            assertFalse(registry.frozen(owner, first.id()));
            assertEquals("Copper", profiles.get(first.id()).skin());
        }
        assertArrayEquals(before, Files.readAllBytes(metadata));
        var migrated = ProfileStore.readObject(file);
        var bots = migrated.getAsJsonArray("bots");
        bots.add(bots.remove(0));
        Files.writeString(file, migrated.toString());
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(open("Luna"), profiles);
            assertEquals(List.of(first.id(), second), registry.roster(owner));
            registry.setLimit(owner, 3).toCompletableFuture().join();
            assertFalse(registry.frozen(owner, second));
            assertEquals("Luna", registry.displayName(owner, second));
            assertThrows(IllegalArgumentException.class, () -> registry.create(owner, "ＮＯＶＡ"));
            var third = registry.create(owner, "Echo").toCompletableFuture().join();
            assertEquals(List.of(first.id(), second, third), registry.roster(owner));
        }
        assertArrayEquals(original, Files.readAllBytes(marker));
        assertEquals(file, open("Echo"));
    }

    @Test void reopenRetainsId() throws IOException {
        Path file = open("MineBot");
        assertEquals(world.toAbsolutePath().normalize().resolve("minebot"), file.getParent());
        byte[] original = Files.readAllBytes(file);
        assertEquals(file, open("minebot"));
        assertArrayEquals(original, Files.readAllBytes(file));
        try (var files = Files.list(file.getParent())) {
            assertEquals(Set.of(file, file.resolveSibling("profiles.json")), Set.copyOf(files.toList()));
        }
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            var ids = registry.resolve(owner, "MineBot");
            assertEquals(1, ids.size());
            var binding = registry.binding(owner, ids.getFirst());
            assertTrue(BodyIdentity.synthetic(binding));
            assertEquals(8, binding.body().version());
            assertNotEquals(owner, binding.body());
            assertEquals("MineBot", registry.displayName(owner, binding.id()));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, binding.name()));
        }
    }

    @Test void changedOwnerRejected() throws IOException {
        Path file = open("MineBot");
        byte[] original = Files.readAllBytes(file);
        assertThrows(IOException.class, () -> LocalRegistration.open(world, UUID.randomUUID(), "MineBot"));
        assertArrayEquals(original, Files.readAllBytes(file));
    }

    @Test void orphanStateFailsClosed() throws IOException {
        Path dir = Files.createDirectory(world.resolve("minebot"));
        Path marker = Files.writeString(dir.resolve(UUID.randomUUID() + ".state"), "ACTIVE");
        assertThrows(IOException.class, () -> open("MineBot"));
        assertEquals("ACTIVE", Files.readString(marker));
        try (var files = Files.list(dir)) {
            assertEquals(List.of(marker), files.toList());
        }
    }

    @Test void renamedAliasSurvives() throws IOException {
        Path file = open("MineBot");
        BotId id;
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            id = registry.resolve(owner, "MineBot").getFirst();
            registry.rename(owner, id, "小星");
        }
        byte[] original = Files.readAllBytes(file);
        assertThrows(IOException.class, () -> open("MineBot"));
        assertThrows(IOException.class, () -> open("all"));
        assertArrayEquals(original, Files.readAllBytes(file));
        assertEquals(file, open("小星"));
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            assertEquals(List.of(id), registry.resolve(owner, "小星"));
            registry.renameAsync(owner, id, null).toCompletableFuture().join();
            assertEquals("MineBot", registry.displayName(owner, id));
        }
        assertEquals(file, open("MineBot"));
        assertThrows(IOException.class, () -> open("小星"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void c1OwnInternalNameOnlyAllowsOfflineRecovery(boolean lower) throws IOException {
        Path file = open("MineBot");
        var binding = loggedOut(file);
        Path receipt = file.resolveSibling(binding.body() + ".state");
        byte[] original = Files.readAllBytes(receipt);
        String alias = lower ? binding.name().toLowerCase(java.util.Locale.ROOT) : binding.name();
        // C1 accepted its own registered name (including case variants) as an alias.
        Files.writeString(file.resolveSibling("profiles.json"), """
                {"profiles":[{"id":"%s","alias":"%s","skin":null}]}""".formatted(binding.id().value(), alias));
        assertThrows(IOException.class, () -> LocalRegistration.open(world, UUID.randomUUID(), alias));
        assertThrows(IOException.class, () -> open("MineBot"));
        Files.writeString(receipt, "ACTIVE");
        assertThrows(IOException.class, () -> open(alias));
        Files.write(receipt, original);
        assertEquals(file, open(alias));
        try (var profiles = ProfileStore.open(world)) {
            assertThrows(IOException.class, () -> BotRegistry.load(file, world.getFileName().toString(), profiles,
                    (b, name) -> BotRegistry.Verdict.CONFLICT));
        }
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            assertEquals(java.util.Map.of(binding.id(), alias), registry.localRoster(owner));
            assertTrue(registry.renameOnly(owner));
            assertFalse(registry.renameOnly(UUID.randomUUID()));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, alias));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "all"));
            assertThrows(IllegalArgumentException.class, () -> registry.addLocal(owner));
            assertThrows(IllegalArgumentException.class, () -> registry.rename(owner, binding.id(), "Atlas"));
            assertThrows(IllegalArgumentException.class, () -> registry.renameLocal(owner, binding.id(), binding.name()));
            registry.renameLocal(owner, binding.id(), "Atlas").toCompletableFuture().join();
            assertFalse(registry.renameOnly(owner));
        }
        assertArrayEquals(original, Files.readAllBytes(receipt));
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(open("Atlas"), profiles);
            assertEquals(binding, registry.binding(owner, registry.resolve(owner, "Atlas").getFirst()));
            assertThrows(IllegalArgumentException.class, () -> registry.rename(owner, binding.id(), alias));
        }
    }

    @Test void internalAliasExceptionDoesNotExtendToSkinsOrPairs() throws IOException {
        Path file = open("MineBot");
        var metadata = file.resolveSibling("profiles.json");
        var rows = ProfileStore.readObject(metadata);
        var first = rows.getAsJsonArray("profiles").get(0).getAsJsonObject();
        String internal = ProfileStore.readObject(file).getAsJsonArray("bots").get(0).getAsJsonObject()
                .get("name").getAsString();
        first.addProperty("alias", internal);
        first.addProperty("skin", "Copper");
        String original = Files.readString(metadata);
        Files.writeString(metadata, rows.toString());
        assertThrows(IOException.class, () -> open(internal));
        Files.writeString(metadata, original);
        try (var profiles = ProfileStore.open(world)) {
            twoSlots(file, profiles).addLocal(owner).toCompletableFuture().join();
        }
        var pair = ProfileStore.readObject(metadata);
        pair.getAsJsonArray("profiles").get(0).getAsJsonObject().addProperty("alias", internal);
        Files.writeString(metadata, pair.toString());
        assertThrows(IOException.class, () -> open(internal));
        assertThrows(IOException.class, () -> open("Nova"));
    }

    @Test void validSkinReopens() throws IOException {
        Path file = open("MineBot");
        var texture = new ProfileStore.Texture(UUID.randomUUID(), "value", "signature");
        BotId id;
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            id = registry.resolve(owner, "MineBot").getFirst();
            profiles.saveTexture(id, "Copper", texture);
            registry.rename(owner, id, "Atlas");
        }
        assertEquals(file, open("Atlas"));
        try (var profiles = ProfileStore.open(world)) {
            assertEquals(new ProfileStore.Profile("Atlas", "Copper", texture), profiles.get(id));
        }
        Path metadata = file.resolveSibling("profiles.json");
        var doc = ProfileStore.readObject(metadata);
        doc.getAsJsonArray("profiles").get(0).getAsJsonObject().getAsJsonObject("texture").remove("signature");
        rejectUnchanged(metadata, doc.toString());
    }

    @Test void localAliasCannotBeItsInternalName() throws IOException {
        Path file = open("MineBot");
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            var id = registry.resolve(owner, "MineBot").getFirst();
            String internal = registry.binding(owner, id).name();
            assertThrows(IllegalArgumentException.class, () -> registry.rename(owner, id, internal));
        }
    }

    @Test void addOnceAndResumeBoth() throws Exception {
        Path file = open("MineBot");
        var first = loggedOut(file);
        Path state = file.resolveSibling(first.body() + ".state");
        Path data = world.resolve(WorldApi.directory(LevelResource.PLAYER_DATA_DIR)).resolve(first.body() + ".dat");
        byte[] receipt = Files.readAllBytes(state), inventory = Files.readAllBytes(data);
        var texture = new ProfileStore.Texture(UUID.randomUUID(), "value", "signature");
        BotRegistry.Binding second;
        try (var profiles = ProfileStore.open(world)) {
            var registry = twoSlots(file, profiles);
            profiles.saveTexture(first.id(), "Copper", texture);
            registry.rename(owner, first.id(), "Atlas");
            var gate = pauseWriter(profiles);
            CompletableFuture<BotId> adding;
            try {
                adding = registry.addLocal(owner).toCompletableFuture();
                assertFalse(adding.isDone());
                assertEquals(List.of(first.id()), registry.resolve(owner, "all"));
                assertThrows(IllegalArgumentException.class, () -> registry.addLocal(owner));
                assertThrows(IllegalArgumentException.class, () -> registry.rename(owner, first.id(), "Nova"));
            } finally {
                gate.complete(null);
            }
            second = registry.binding(owner, adding.join());
            assertTrue(BodyIdentity.synthetic(second));
            assertNotEquals(first.body(), second.body());
            assertTrue(registry.reserves(second.body()));
            assertTrue(registry.reserves(second.name()));
            assertEquals(List.of(first.id(), second.id()), registry.resolve(owner, "Atlas,Nova"));
            assertThrows(IllegalArgumentException.class, () -> registry.addLocal(owner));
            registry.rename(owner, second.id(), "小星");
            assertThrows(IllegalArgumentException.class, () -> registry.rename(owner, first.id(), "ＮＯＶＡ"));
            assertThrows(IllegalArgumentException.class, () -> registry.rename(owner, second.id(), "minebot"));
            assertThrows(IllegalArgumentException.class, () -> registry.rename(owner, first.id(), second.name()));
            assertThrows(IllegalArgumentException.class, () -> registry.rename(owner, first.id(), "小星"));
        }
        assertArrayEquals(receipt, Files.readAllBytes(state));
        assertArrayEquals(inventory, Files.readAllBytes(data));
        assertEquals(file, open("Atlas"));
        assertEquals(file, open("小星"));
        assertThrows(IOException.class, () -> open("Nova"));
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            assertEquals(first, registry.binding(owner, first.id()));
            assertEquals(second, registry.binding(owner, second.id()));
            assertEquals(new ProfileStore.Profile("Atlas", "Copper", texture), profiles.get(first.id()));
            assertEquals(List.of("Atlas", "小星"), List.copyOf(registry.localRoster(owner).values()));
            assertThrows(IllegalArgumentException.class, () -> registry.addLocal(owner));
            registry.renameLocal(owner, second.id(), null).toCompletableFuture().join();
            assertEquals(List.of(second.id()), registry.resolve(owner, "Nova"));
        }
        assertEquals(file, open("Nova"));
    }

    @Test void collisionOrForeignSaveFailsClosed() throws IOException {
        Path file = open("MineBot");
        try (var profiles = ProfileStore.open(world)) {
            var registry = twoSlots(file, profiles);
            byte[] before = Files.readAllBytes(file);
            var first = registry.resolve(owner, "MineBot").getFirst();
            registry.rename(owner, first, "Ｎｏｖａ");
            assertThrows(IllegalArgumentException.class, () -> registry.addLocal(owner));
            profiles.flush().join();
            assertEquals(List.of(first), registry.resolve(owner, "Nova"));
            registry.renameAsync(owner, first, null).toCompletableFuture().join();
            assertThrows(IllegalArgumentException.class, () -> registry.addLocal(UUID.randomUUID()));
            var orphan = Files.writeString(file.resolveSibling(UUID.randomUUID() + ".state"), "foreign");
            assertThrows(CompletionException.class, () -> registry.addLocal(owner).toCompletableFuture().join());
            assertEquals("foreign", Files.readString(orphan));
            assertArrayEquals(before, Files.readAllBytes(file));
            Files.delete(orphan);
            assertEquals(List.of(first), registry.resolve(owner, "all"));
            registry.addLocal(owner).toCompletableFuture().join();
        }
        String pair = Files.readString(file);
        var doc = ProfileStore.readObject(file);
        var rows = doc.getAsJsonArray("bots");
        rows.get(1).getAsJsonObject().addProperty("owner", UUID.randomUUID().toString());
        rejectUnchanged(file, doc.toString());
        rows.set(1, rows.get(0));
        rejectUnchanged(file, doc.toString());
        Files.writeString(file, pair);
        Path metadata = file.resolveSibling("profiles.json");
        doc = ProfileStore.readObject(metadata);
        rows = doc.getAsJsonArray("profiles");
        rows.get(1).getAsJsonObject().addProperty("alias", "ＭｉｎｅＢｏｔ");
        rejectUnchanged(metadata, doc.toString());
        rows.remove(1);
        rejectUnchanged(metadata, doc.toString());
    }

    @Test void activeFirstIsNotReopenedByAppend() throws IOException {
        Path file = open("MineBot");
        try (var profiles = ProfileStore.open(world)) {
            var registry = twoSlots(file, profiles);
            var first = registry.binding(owner, registry.resolve(owner, "MineBot").getFirst());
            var save = new BodySave(world, first);
            var claim = save.claim();
            var state = file.resolveSibling(first.body() + ".state");
            String active = Files.readString(state);
            registry.addLocal(owner).toCompletableFuture().join();
            assertEquals(active, Files.readString(state));
            save.cancel(claim);
        }
        assertEquals(file, open("Nova"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void appendCallbackCanCloseAndDrainLaterWrites(boolean edit) throws Exception {
        Path file = open("MineBot");
        var profiles = ProfileStore.open(world);
        var registry = twoSlots(file, profiles);
        var gate = pauseWriter(profiles);
        var added = registry.addLocal(owner);
        var ready = edit ? added.thenAccept(id -> profiles.save(id, "Luna", null)) : added;
        var closing = ready.thenRun(profiles::close).toCompletableFuture();
        gate.complete(null);
        closing.get(5, java.util.concurrent.TimeUnit.SECONDS);
        String name = edit ? "Luna" : "Nova";
        assertEquals(file, open(name));
        try (var reopened = ProfileStore.open(world)) {
            assertEquals(List.of(added.toCompletableFuture().join()), registry(file, reopened).resolve(owner, name));
        }
    }

    @Test void queuedAddCannotCreateCompanionAfterCloseStarts() throws Exception {
        Path file = open("MineBot");
        var profiles = ProfileStore.open(world);
        var registry = twoSlots(file, profiles);
        byte[] original = Files.readAllBytes(file);
        var first = registry.resolve(owner, "MineBot").getFirst();
        var gate = pauseWriter(profiles);
        var adding = registry.addLocal(owner).toCompletableFuture();
        var closing = CompletableFuture.runAsync(profiles::close);
        try {
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            while (!profiles.disabled(first) && System.nanoTime() < deadline) Thread.sleep(1);
            assertTrue(registry.localRoster(owner).isEmpty());
        } finally {
            gate.complete(null);
            closing.join();
        }
        assertThrows(CompletionException.class, adding::join);
        assertArrayEquals(original, Files.readAllBytes(file));
        assertEquals(file, open("MineBot"));
    }

    @Test void partialOrReplacedMetadataIsNotOverwrittenByALaterEdit() throws IOException {
        Path file = open("MineBot");
        var profiles = ProfileStore.open(world);
        var registry = registry(file, profiles);
        var first = registry.resolve(owner, "MineBot").getFirst();
        Path metadata = file.resolveSibling("profiles.json");
        var doc = ProfileStore.readObject(metadata);
        var rows = doc.getAsJsonArray("profiles");
        var orphan = rows.get(0).getAsJsonObject().deepCopy();
        orphan.addProperty("id", UUID.randomUUID().toString());
        rows.add(orphan);
        Files.writeString(metadata, doc.toString());
        var write = registry.renameLocal(owner, first, "Atlas").toCompletableFuture();
        assertThrows(CompletionException.class, profiles::close);
        assertThrows(CompletionException.class, write::join);
        assertEquals(doc.toString(), Files.readString(metadata));
        assertThrows(IOException.class, () -> open("MineBot"));
    }

    @Test void localRenameRepairsOnlyExternalAliasConflicts() throws IOException {
        Path file = open("MineBot");
        var blocked = new java.util.HashSet<String>();
        blocked.add("MineBot");
        try (var profiles = ProfileStore.open(world)) {
            var registry = BotRegistry.load(file, world.getFileName().toString(), profiles,
                    (b, name) -> blocked.contains(name) || blocked.contains(b.name())
                            ? BotRegistry.Verdict.CONFLICT : BotRegistry.Verdict.VERIFIED);
            var roster = registry.localRoster(owner);
            var first = roster.keySet().iterator().next();
            assertEquals("MineBot", roster.get(first));
            assertTrue(registry.localRoster(UUID.randomUUID()).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "MineBot"));
            assertThrows(IllegalArgumentException.class, () -> registry.renameLocal(UUID.randomUUID(), first, "Atlas"));
            registry.renameLocal(owner, first, "Atlas").toCompletableFuture().join();
            assertEquals("MineBot", roster.get(first));
            assertEquals(List.of(first), registry.resolve(owner, "Atlas"));
            blocked.add("Nova");
            registry.setLimit(owner, 2).toCompletableFuture().join();
            assertThrows(IllegalArgumentException.class, () -> registry.addLocal(owner));
            assertThrows(IllegalArgumentException.class, () -> registry.renameLocal(owner, first, "Nova"));
            blocked.add(registry.binding(owner, first).name());
            assertThrows(IllegalArgumentException.class, () -> registry.renameLocal(owner, first, "Rescue"));
        }
        assertEquals(file, open("Atlas"));
    }

    @Test void combinedProfileLimitIncludesTextureAndBothAliases() throws IOException {
        Path file = open("MineBot");
        try (var profiles = ProfileStore.open(world)) {
            var registry = twoSlots(file, profiles);
            var first = registry.resolve(owner, "MineBot").getFirst();
            var second = registry.addLocal(owner).toCompletableFuture().join();
            registry.rename(owner, first, "星".repeat(11_000));
            assertThrows(IllegalArgumentException.class, () -> registry.rename(owner, second, "月".repeat(11_000)));
            registry.rename(owner, second, "月".repeat(10_000));
            var texture = new ProfileStore.Texture(UUID.randomUUID(), "A".repeat(4000), "sig");
            assertThrows(IllegalArgumentException.class, () -> profiles.saveTexture(second, "Copper", texture));
            assertNull(profiles.get(second).skin());
        }
        assertEquals(file, open("月".repeat(10_000)));
    }

    @Test void changedWorldVersionOrIdentityFailsClosed() throws IOException {
        Path file = open("MineBot");
        String original = Files.readString(file);
        for (String key : List.of("world", "body", "id", "name")) {
            var document = ProfileStore.readObject(new java.io.StringReader(original));
            document.getAsJsonArray("bots").get(0).getAsJsonObject().addProperty(key,
                    key.equals("name") ? "MB-impostor" : UUID.randomUUID().toString());
            rejectUnchanged(file, document.toString());
        }
        var document = ProfileStore.readObject(new java.io.StringReader(original));
        document.addProperty("dataVersion", -1);
        rejectUnchanged(file, document.toString());
        int current = SharedConstants.getCurrentVersion().dataVersion().version();
        document.addProperty("dataVersion", new java.math.BigDecimal(current + ".000000000000000001"));
        rejectUnchanged(file, document.toString());
        rejectUnchanged(file, "{");
    }

    @Test void dedicatedConfigCannotOptIntoTheOwnerCamp() throws IOException {
        Path config = Files.copy(open("MineBot"), world.resolve("bots.json"));
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(config, profiles);
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "all"));
        }
    }

    @Test void unclaimedBodyAlongsideAnExistingRegistrationBlocksAdmission() throws IOException {
        Path file = open("MineBot");
        Path dir = Files.createDirectories(world.resolve(WorldApi.directory(LevelResource.PLAYER_DATA_DIR)));
        byte[] original = Files.readAllBytes(file);
        rejectUnchanged(dir.resolve("a53ae532-f4ef-813b-892f-88ea9d938455.dat_old"), "unclaimed");
        assertArrayEquals(original, Files.readAllBytes(file));
    }

    @Test void orphanOrMismatchedProfileIsNeverReassigned() throws IOException {
        Path registration = open("MineBot");
        Path file = registration.resolveSibling("profiles.json");
        Files.delete(file);
        assertThrows(IOException.class, () -> open("MineBot"));
        assertTrue(Files.notExists(file));
        rejectUnchanged(file, "{\"profiles\":[{\"id\":\"" + UUID.randomUUID() + "\"}]}");
        Files.delete(registration);
        rejectUnchanged(file, "{\"profiles\":[]}");
        assertTrue(Files.notExists(registration));
    }

    @Test void lostDirectoryDoesNotOrphanAnExistingBody() throws IOException {
        Path dir = Files.createDirectories(world.resolve(WorldApi.directory(LevelResource.PLAYER_DATA_DIR)));
        Path data = dir.resolve("a53ae532-f4ef-813b-892f-88ea9d938455.dat");
        rejectUnchanged(data, "unclaimed");
        assertTrue(Files.notExists(world.resolve("minebot")));
    }

    @Test void interruptedBodyClaimIsNotAdmitted() throws IOException {
        Path file = open("MineBot");
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            var id = registry.resolve(owner, "MineBot").getFirst();
            new BodySave(world, registry.binding(owner, id)).claim();
        }
        byte[] original = Files.readAllBytes(file);
        assertThrows(IOException.class, () -> open("MineBot"));
        assertArrayEquals(original, Files.readAllBytes(file));
    }

    @Test void anInterruptedLocalBodyKeepsItsSlotWithoutDisablingOtherCompanions() throws IOException {
        Path file = open("MineBot");
        BotRegistry.Binding first;
        BotId second;
        try (var profiles = ProfileStore.open(world)) {
            var registry = twoSlots(file, profiles);
            first = registry.binding(owner, registry.resolve(owner, "MineBot").getFirst());
            second = registry.create(owner, "Nova").toCompletableFuture().join();
            new BodySave(world, first).claim();
        }
        var marker = file.resolveSibling(first.body() + ".state");
        byte[] original = Files.readAllBytes(marker);
        assertThrows(IOException.class, () -> open("MineBot"));
        assertEquals(file, open("Nova"));
        assertEquals(file, LocalRegistration.prepare(world, owner));
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            assertEquals(List.of(first.id(), second), registry.roster(owner));
            assertEquals(List.of(first.id(), second), registry.registrations().stream().map(BotRegistry.Binding::id).toList());
            assertEquals(List.of(second), registry.resolve(owner, "all"));
            assertTrue(registry.frozen(owner, first.id()));
            assertFalse(registry.frozen(owner, second));
            assertThrows(IllegalArgumentException.class, () -> registry.binding(owner, first.id()));
            assertThrows(IllegalArgumentException.class, () -> registry.renameLocal(owner, first.id(), "Takeover"));
            registry.resetLimit(owner).toCompletableFuture().join();
            assertTrue(registry.frozen(owner, second));
            assertThrows(IllegalArgumentException.class, () -> registry.create(owner, "Replacement"));
        }
        assertArrayEquals(original, Files.readAllBytes(marker));
    }

    private BotRegistry.Binding loggedOut(Path file) throws IOException {
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            var binding = registry.binding(owner, registry.resolve(owner, "MineBot").getFirst());
            recordLogout(binding);
            return binding;
        }
    }

    private void recordLogout(BotRegistry.Binding binding) throws IOException {
        var save = new BodySave(world, binding);
        save.claim();
        var tag = new CompoundTag();
        tag.store("UUID", UUIDUtil.CODEC, binding.body());
        tag.putInt("DataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        tag.putString("Dimension", "minecraft:overworld");
        tag.putInt("playerGameType", 0);
        tag.store("Pos", Vec3.CODEC, new Vec3(3.5, 64, 4.5));
        tag.putFloat("Health", 7);
        tag.putInt("foodLevel", 9);
        var inventory = new ListTag();
        var stack = new CompoundTag();
        stack.putString("id", "minecraft:iron_ingot");
        stack.putInt("count", 7);
        stack.putByte("Slot", (byte) 0);
        inventory.add(stack);
        tag.put("Inventory", inventory);
        save.stamp(tag, false);
        Path data = Files.createDirectories(world.resolve(WorldApi.directory(LevelResource.PLAYER_DATA_DIR)));
        NbtIo.writeCompressed(tag, data.resolve(binding.body() + ".dat"));
        save.confirm(tag, false);
    }

    @Test void dedicatedFirstImportCannotPinAnotherOwnerOverALegacyLogout() throws IOException {
        UUID wrong = UUID.randomUUID();
        UUID unaffected = UUID.randomUUID();
        var binding = new BotRegistry.Binding(new BotId(UUID.fromString("e31c765a-aed2-4f73-93fb-dd3360f0382f")),
                owner, UUID.fromString("e31c765a-aed2-8f73-93fb-dd3360f0382f"), "MB-Scout",
                new BotRegistry.Camp("minecraft:overworld", 1, 64, 2));
        var file = world.resolve("bots.json");
        var state = world.resolve("minebot").resolve(binding.body() + ".state");
        String row = """
                {"world":"%s","id":"%s","owner":"%s","body":"%s","name":"%s",
                 "camp":{"dimension":"minecraft:overworld","x":1,"y":64,"z":2}}
                """;
        var later = new BotId(UUID.fromString("aa1c765a-aed2-4f73-93fb-dd3360f0382f"));
        var other = new BotId(UUID.fromString("cc1c765a-aed2-4f73-93fb-dd3360f0382f"));
        var guest = new BotId(UUID.fromString("bb1c765a-aed2-4f73-93fb-dd3360f0382f"));
        String rest = row.formatted(world.getFileName(), later.value(), owner,
                "aa1c765a-aed2-8f73-93fb-dd3360f0382f", "MB-Nova") + ","
                + row.formatted(world.getFileName(), other.value(), wrong,
                "cc1c765a-aed2-8f73-93fb-dd3360f0382f", "MB-Star") + ","
                + row.formatted(world.getFileName(), guest.value(), unaffected,
                "bb1c765a-aed2-8f73-93fb-dd3360f0382f", "MB-Guest");
        String template = "{\"bots\":[" + row + "," + rest + "]}";
        byte[] receipt;
        try (var profiles = ProfileStore.open(world)) {
            recordLogout(binding);
            receipt = Files.readAllBytes(state);
            Files.writeString(file, template.formatted(world.getFileName(), binding.id().value(), wrong, binding.body(), binding.name()));
            var registry = registry(file, profiles);
            assertThrows(IllegalArgumentException.class, () -> registry.binding(wrong, binding.id()));
            assertFalse(registry.canCreate(wrong));
            assertTrue(registry.roster(wrong).isEmpty());
            assertTrue(registry.frozen(wrong, other));
            assertTrue(registry.roster(owner).isEmpty(), "Do not pin the later row ahead of the real owner's first slot");
            assertFalse(registry.canCreate(owner));
            assertTrue(registry.frozen(owner, later));
            assertEquals(List.of(guest), registry.roster(unaffected));
            assertFalse(registry.frozen(unaffected, guest));
            assertEquals(List.of(guest), registry.registrations().stream().map(BotRegistry.Binding::id).toList());
        }
        Files.writeString(file, template.formatted(world.getFileName(), binding.id().value(), owner, binding.body(), binding.name()));
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            assertEquals(List.of(binding.id(), later), registry.roster(owner));
            assertFalse(registry.frozen(owner, binding.id()));
            assertTrue(registry.frozen(owner, later));
            assertEquals(List.of(guest), registry.roster(unaffected));
            assertEquals(binding, registry.binding(owner, binding.id()));
            assertEquals(List.of(other), registry.roster(wrong));
            assertFalse(registry.frozen(wrong, other));
        }
        assertArrayEquals(receipt, Files.readAllBytes(state));
    }

    @ParameterizedTest
    @ValueSource(strings = {"stats", "legacy", "advancements", "backup"})
    void restoredBodyRejectsRedirectedFiles(String kind) throws IOException {
        Path file = open("MineBot");
        var binding = loggedOut(file);
        String folder = switch (kind) {
            case "advancements" -> WorldApi.directory(LevelResource.PLAYER_ADVANCEMENTS_DIR);
            case "backup" -> WorldApi.directory(LevelResource.PLAYER_DATA_DIR);
            default -> WorldApi.directory(LevelResource.PLAYER_STATS_DIR);
        };
        String name = kind.equals("legacy") ? binding.name() : binding.body().toString();
        var dir = Files.createDirectories(world.resolve(folder));
        var path = dir.resolve(name + (kind.equals("backup") ? ".dat_old" : ".json"));
        var target = Files.writeString(dir.resolve(owner + ".json"), "owner data");
        assertEquals(file, open("MineBot"));
        try {
            Files.createSymbolicLink(path, target.toAbsolutePath());
        } catch (UnsupportedOperationException | FileSystemException noLinkPrivilege) {
            // Windows without symlink privileges still exercises the non-regular-file check.
            Files.createDirectory(path);
            target = Files.writeString(path.resolve("preserve"), "owner data");
        }
        byte[] before = Files.readAllBytes(file);
        assertThrows(IOException.class, () -> open("MineBot"));
        assertEquals("owner data", Files.readString(target));
        assertArrayEquals(before, Files.readAllBytes(file));
        if (Files.isSymbolicLink(path)) Files.delete(path);
        else {
            Files.delete(target);
            Files.delete(path);
        }
        Files.writeString(path, "{}");
        assertEquals(file, open("MineBot"));
    }

    private static List<String> playerDirectories() {
        return List.of(WorldApi.directory(LevelResource.PLAYER_OLD_DATA_DIR),
                WorldApi.directory(LevelResource.PLAYER_DATA_DIR),
                WorldApi.directory(LevelResource.PLAYER_STATS_DIR),
                WorldApi.directory(LevelResource.PLAYER_ADVANCEMENTS_DIR));
    }

    @ParameterizedTest
    @MethodSource("playerDirectories")
    void invalidPlayerDirectoryChainCannotInitialize(String directory) throws IOException {
        var path = world.resolve(directory);
        Files.createDirectories(path.getParent());
        var target = Files.createDirectory(world.resolve("foreign"));
        var marker = Files.writeString(target.resolve("preserve"), "owner data");
        try {
            Files.createSymbolicLink(path, target.toAbsolutePath());
        } catch (UnsupportedOperationException | FileSystemException noLinkPrivilege) {
            marker = Files.writeString(path, "owner data");
        }
        assertThrows(IOException.class, () -> open("MineBot"));
        assertEquals("owner data", Files.readString(marker));
        assertTrue(Files.notExists(world.resolve("minebot")));
    }

    @Test void oversizedNicknameCannotDisableTheNextJoin() throws IOException {
        Path file = open("MineBot");
        Path profile = file.resolveSibling("profiles.json");
        byte[] original = Files.readAllBytes(profile);
        try (var profiles = ProfileStore.open(world)) {
            var registry = registry(file, profiles);
            var id = registry.resolve(owner, "MineBot").getFirst();
            assertThrows(IllegalArgumentException.class, () -> registry.rename(owner, id, "星".repeat(22_000)));
            assertEquals("MineBot", registry.displayName(owner, id));
        }
        assertArrayEquals(original, Files.readAllBytes(profile));
        assertEquals(file, open("MineBot"));
    }

    private void rejectUnchanged(Path file, String content) throws IOException {
        Files.writeString(file, content);
        assertThrows(IOException.class, () -> open("MineBot"));
        assertEquals(content, Files.readString(file));
    }
}
