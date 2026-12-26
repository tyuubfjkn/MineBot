package dev.minebot.release;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static org.junit.jupiter.api.Assertions.*;

class DistributionTest {
    private static final Path MOD = Path.of("build/libs/minebot.jar");
    private static final Path ADMIN = Path.of("admin/build/distributions/minebot-admin.zip");
    @TempDir Path temp;

    @Test void excludeTestAndSecretFiles() throws IOException {
        Path fixture = Files.copy(MOD, temp.resolve("polluted.jar"));
        put(fixture, "etc/minebot/api-key", "fake-test-value");
        put(fixture, "fabric.mod.json", "{\"entrypoints\":{\"fabric-gametest\":[\"dev.minebot.BootTest\"]}}");
        assertThrows(IllegalStateException.class, () -> DistributionVerifier.verify(fixture, ADMIN));

        DistributionVerifier.verify(MOD, ADMIN);
        try (var jar = new ZipFile(MOD.toFile())) {
            String descriptor = new String(jar.getInputStream(jar.getEntry("fabric.mod.json")).readAllBytes(), UTF_8);
            assertFalse(descriptor.contains("fabric-gametest"));
            assertNull(jar.getEntry("etc/minebot/api-key"));
            assertNotNull(jar.getEntry("dev/minebot/protocol/ChatReply.class"));
            assertNull(jar.getEntry("dev/minebot/admin/Setup.class"));
        }
    }

    @Test void rejectsEachUnexpectedFileIndependently() throws IOException {
        Path jar = temp.resolve("mod.jar");
        for (String name : new String[] {"config/minebot/provider.json", "world/level.dat", "logs/latest.log",
                "dev/minebot/SessionFixture.class", "dev/minebot/admin/Setup.class", "com/google/gson/Gson.class"}) {
            Files.copy(MOD, jar, REPLACE_EXISTING);
            put(jar, name, "not production");
            assertThrows(IllegalStateException.class, () -> DistributionVerifier.verify(jar, ADMIN), name);
        }
    }

    @Test void rejectsChangesHiddenUnderExpectedNames() throws IOException {
        Path jar = temp.resolve("mod.jar");
        for (String name : new String[] {"examples/bots.json", "prompts/intent-en.txt", "dev/minebot/MineBot.class",
                "fabric.mod.json", "META-INF/MANIFEST.MF"}) {
            Files.copy(MOD, jar, REPLACE_EXISTING);
            put(jar, name, "{\"apiKey\":\"fake-test-value\"}");
            assertThrows(IllegalStateException.class, () -> DistributionVerifier.verify(jar, ADMIN), name);
        }
    }

    @Test void refusesUnrelatedManifestAttributes() throws IOException {
        Path jar = Files.copy(MOD, temp.resolve("manifest.jar"));
        put(jar, "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nFabric-Api-Key: fake-test-value\r\n\r\n");
        assertThrows(IllegalStateException.class, () -> DistributionVerifier.verify(jar, ADMIN));
    }

    @Test void rejectsPersonalConfigurationPlacedInTheSourceExamples() throws IOException {
        Path jar = Files.copy(MOD, temp.resolve("custom.jar"));
        Path source = Path.of("src/main/resources");
        Path resources = temp.resolve("resources");
        try (var files = Files.walk(source)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path copy = resources.resolve(source.relativize(file));
                Files.createDirectories(copy.getParent());
                Files.copy(file, copy);
            }
        }
        String config = "{\"enableAI\":true,\"apiKey\":\"fake-test-value\"}";
        Files.writeString(resources.resolve("examples/policy.json"), config);
        put(jar, "examples/policy.json", config);
        assertThrows(IllegalStateException.class, () -> DistributionVerifier.verifyServer(jar, resources));
    }

    @Test void requiresProductionClassesInBothApplications() throws IOException {
        Path jar = Files.copy(MOD, temp.resolve("missing.jar"));
        try (var fs = FileSystems.newFileSystem(jar)) {
            Files.delete(fs.getPath("dev/minebot/protocol/ProviderPair.class"));
        }
        assertThrows(IllegalStateException.class, () -> DistributionVerifier.verify(jar, ADMIN));
        Path zip = Files.copy(ADMIN, temp.resolve("missing.zip"));
        try (var fs = FileSystems.newFileSystem(zip)) {
            Files.delete(adminJar(fs));
        }
        assertThrows(IllegalStateException.class, () -> DistributionVerifier.verify(MOD, zip));
    }

    @Test void checksTheLauncherLibrariesAndNestedAdminClasses() throws IOException {
        Path zip = temp.resolve("admin.zip");
        for (String name : new String[] {"bin/minebot", "lib/gson-2.15.0.jar", ".env", "licenses/gson-LICENSE.txt"}) {
            Files.copy(ADMIN, zip, REPLACE_EXISTING);
            put(zip, "minebot-admin/" + name, "fake-test-value");
            assertThrows(IllegalStateException.class, () -> DistributionVerifier.verify(MOD, zip), name);
        }
        Files.copy(ADMIN, zip, REPLACE_EXISTING);
        try (var fs = FileSystems.newFileSystem(zip)) {
            Path nested = adminJar(fs);
            Path local = Files.copy(nested, temp.resolve("setup.jar"));
            put(local, "dev/minebot/admin/SetupTest.class", "test bytes");
            Files.copy(local, nested, REPLACE_EXISTING);
        }
        assertThrows(IllegalStateException.class, () -> DistributionVerifier.verify(MOD, zip));
    }

    private static Path adminJar(FileSystem fs) {
        return fs.getPath("/minebot-admin/lib/admin-" + System.getProperty("minebot.version") + ".jar");
    }

    private static void put(Path file, String name, String text) throws IOException {
        try (var fs = FileSystems.newFileSystem(file)) {
            Path path = fs.getPath("/" + name);
            Files.createDirectories(path.getParent());
            Files.writeString(path, text);
        }
    }
}
