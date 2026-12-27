package dev.minebot.bot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.world.level.storage.LevelResource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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

    @Test void wrongNameDoesNotCreate() {
        for (String name : List.of("MienBot", "MıneBot", "all", "MineBot,MineBot", ""))
            assertThrows(IOException.class, () -> open(name));
        assertThrows(IOException.class, () -> LocalRegistration.open(world, new UUID(0, 0), "MineBot"));
        assertTrue(Files.notExists(world.resolve("minebot")));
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
            registry.rename(owner, id, null);
            assertEquals("MineBot", registry.displayName(owner, id));
        }
        assertEquals(file, open("MineBot"));
        assertThrows(IOException.class, () -> open("小星"));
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
        Path dir = Files.createDirectories(world.resolve(LevelResource.PLAYER_DATA_DIR.id()));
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
        Path dir = Files.createDirectories(world.resolve(LevelResource.PLAYER_DATA_DIR.id()));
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

    private void rejectUnchanged(Path file, String content) throws IOException {
        Files.writeString(file, content);
        assertThrows(IOException.class, () -> open("MineBot"));
        assertEquals(content, Files.readString(file));
    }
}
