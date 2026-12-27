package dev.minebot.release;

import com.google.gson.JsonParser;
import dev.minebot.protocol.StrictJson;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static org.junit.jupiter.api.Assertions.*;

class DistributionTest {
    private static final Path MOD = Path.of(System.getProperty("minebot.mod"));
    private static final String TARGET = System.getProperty("minebot.target");
    private static final Path ADMIN = Path.of("admin/build/distributions/minebot-admin.zip");
    @TempDir Path temp;

    @Test void rejectsUnknownTargetsAndMismatchedOutputPaths() {
        for (String key : List.of("minebot.target", "minebot.output", "minebot.mod", "minebot.devMod", "minebot.reference")) {
            var options = new Properties();
            for (String name : List.of("minebot.target", "minebot.output", "minebot.mod", "minebot.devMod")) {
                options.setProperty(name, System.getProperty(name));
            }
            options.setProperty(key, key.equals("minebot.target") ? "../26.4" : temp.resolve("other").toString());
            assertThrows(IllegalStateException.class, () -> ReleaseTarget.read(options), key);
        }
    }

    @Test void rejectsDuplicateAndMisplacedSources() throws IOException {
        var sources = new HashSet<String>();
        Path main = temp.resolve("main");
        Path variant = temp.resolve("variant");
        String file = "dev/minebot/world/WorldSource.java";
        for (Path root : List.of(main, variant)) {
            Files.createDirectories(root.resolve(file).getParent());
            Files.createFile(root.resolve(file));
        }
        ProductionClasses.addSources(sources, main, false, false);
        assertThrows(IllegalStateException.class, () -> ProductionClasses.addSources(sources, variant, false, false));
        assertThrows(IllegalStateException.class, () -> ProductionClasses.addSources(new HashSet<>(), main, true, false));
        assertThrows(IllegalStateException.class, () -> ProductionClasses.addSources(new HashSet<>(), main, false, true));
    }

    @Test void keepsVariantWorldSourcesWithoutTrackingWorldData() throws IOException {
        List<String> rules = Files.readAllLines(Path.of(".gitignore"));
        String world = "/src/targets/*/java/dev/minebot/world/";
        int allowDirectory = rules.indexOf("!" + world);
        int ignoreData = rules.indexOf(world + "*");
        int allowJava = rules.indexOf("!" + world + "*.java");
        assertTrue(rules.contains("world/") && rules.indexOf("world/") < allowDirectory
                && allowDirectory < ignoreData && ignoreData < allowJava);
    }

    @Test void rejectsUnexpectedEmptyDirectory() throws IOException {
        Path jar = Files.copy(MOD, temp.resolve("extra-folder.jar"));
        try (var fs = FileSystems.newFileSystem(jar)) {
            Files.createDirectory(fs.getPath("/config"));
        }
        assertThrows(IllegalStateException.class, () -> DistributionVerifier.verify(jar, ADMIN));
    }

    @Test void rejectsAdjacentMinecraftVersionAndMissingOrWrongNamespace() throws IOException {
        Path resources = copyResources();
        DistributionVerifier.verifyMod(MOD, resources);
        Path jar = temp.resolve("wrong-runtime.jar");
        String name = "META-INF/MANIFEST.MF";
        String manifest;
        try (var zip = new ZipFile(MOD.toFile())) {
            manifest = new String(zip.getInputStream(zip.getEntry(name)).readAllBytes(), UTF_8);
        }
        String adjacent = TARGET.equals("26.4") ? "26.4.1" : "26.4";
        for (String invalid : new String[]{
                manifest.replace("Fabric-Minecraft-Version: " + TARGET, "Fabric-Minecraft-Version: " + adjacent),
                manifest.replace("Fabric-Mapping-Namespace: official\r\n", ""),
                manifest.replace("Namespace: official", "Namespace: intermediary"),
                manifest.replace("Namespace: official", "Namespace: official\r\nFabric-Mapping-Namespace: official"),
                manifest.replace("Fabric-Loader-Version: 0.20.1", "Fabric-Loader-Version: 0.20.0")}) {
            assertNotEquals(manifest, invalid);
            Files.copy(MOD, jar, REPLACE_EXISTING);
            put(jar, name, invalid);
            assertThrows(IllegalStateException.class, () -> DistributionVerifier.verifyMod(jar, resources), invalid);
        }
    }

    @Test void rejectsAlteredMixinsEvenWhenPackagedVerbatim() throws IOException {
        Path resources = copyResources();
        DistributionVerifier.verifyMod(MOD, resources);
        String name = "minebot.mixins.json";
        String mixins = Files.readString(resources.resolve(name));
        Path jar = Files.copy(MOD, temp.resolve("altered-mixins.jar"));
        for (String invalid : new String[]{
                mixins.replace("PlacementHook", "LootHook"),
                mixins.replace("HostPacketHook", "PlacementHook"),
                mixins.replace("true", "false"),
                mixins.replace("defaultRequire\": 1", "defaultRequire\": 0")}) {
            assertNotEquals(mixins, invalid);
            Files.writeString(resources.resolve(name), invalid);
            put(jar, name, invalid);
            assertThrows(IllegalStateException.class, () -> DistributionVerifier.verifyMod(jar, resources), invalid);
        }
    }

    @Test void rejectsWrongClassVersionAndPreviewBytecode() throws IOException {
        Path jar = Files.copy(MOD, temp.resolve("wrong-java.jar"));
        try (var fs = FileSystems.newFileSystem(jar)) {
            Path file = fs.getPath("/dev/minebot/MineBot.class");
            byte[] bytes = Files.readAllBytes(file);
            int javaVersion = ReleaseTarget.current().javaVersion();
            String name = "dev/minebot/MineBot.class";
            Set<String> sources = Set.of("dev/minebot/MineBot");
            ProductionClasses.checkClass(name, bytes, javaVersion, sources);
            assertThrows(IllegalStateException.class, () -> ProductionClasses.checkClass(name, bytes, javaVersion, Set.of()));
            bytes[7]--;
            assertThrows(IllegalStateException.class, () -> ProductionClasses.checkClass(name, bytes, javaVersion, sources));
            Files.write(file, bytes);
        }
        assertThrows(IllegalStateException.class, () -> DistributionVerifier.verify(jar, ADMIN));
        try (var fs = FileSystems.newFileSystem(jar)) {
            Path file = fs.getPath("/dev/minebot/MineBot.class");
            byte[] bytes = Files.readAllBytes(file);
            bytes[7]++;
            bytes[4] = bytes[5] = -1;
            assertThrows(IllegalStateException.class, () -> ProductionClasses.checkClass("dev/minebot/MineBot.class",
                    bytes, ReleaseTarget.current().javaVersion(), Set.of("dev/minebot/MineBot")));
            Files.write(file, bytes);
        }
        assertThrows(IllegalStateException.class, () -> DistributionVerifier.verify(jar, ADMIN));
    }

    @Test void universalJar() throws IOException {
        try (var jar = new ZipFile(MOD.toFile())) {
            assertEquals(1, jar.stream().filter(e -> e.getName().equals("fabric.mod.json")).count());
            var descriptor = StrictJson.readObject(new InputStreamReader(
                    jar.getInputStream(jar.getEntry("fabric.mod.json")), UTF_8));
            assertEquals("*", descriptor.get("environment").getAsString());
            assertEquals("=" + TARGET, descriptor.getAsJsonObject("depends").get("minecraft").getAsString());
            assertEquals(JsonParser.parseString("""
                    {"main":["dev.minebot.MineBot"],"client":["dev.minebot.client.MineBotClient"]}
                    """), descriptor.get("entrypoints"));
            assertEquals(1, jar.stream().filter(e -> e.getName().equals("dev/minebot/MineBot.class")).count());
            assertEquals(System.getProperty("minebot.version"), descriptor.get("version").getAsString());
            for (String type : new String[]{"MineBotClient", "PanelConnection", "MineBotScreen", "ModelScreen", "SecretField"}) {
                assertNotNull(jar.getEntry("dev/minebot/client/" + type + ".class"), type);
            }
            assertTrue(jar.stream().noneMatch(e -> e.getName().contains("ClientProbe")));
            var hooks = StrictJson.readObject(new InputStreamReader(
                    jar.getInputStream(jar.getEntry("minebot.mixins.json")), UTF_8));
            assertEquals(JsonParser.parseString("[\"HostPacketHook\",\"IntegratedServerHook\"]"), hooks.get("client"));
            for (var hook : hooks.getAsJsonArray("client")) {
                assertFalse(hooks.getAsJsonArray("mixins").contains(hook));
                assertNotNull(jar.getEntry("dev/minebot/mixin/" + hook.getAsString() + ".class"));
            }
            assertTrue(jar.stream().noneMatch(e -> e.getName().startsWith("dev/minebot/preview/")));
        }
    }

    @Test void shipsMatchingPanelTranslations() throws IOException {
        try (var jar = new ZipFile(MOD.toFile())) {
            var english = jar.getEntry("assets/minebot/lang/en_us.json");
            var chinese = jar.getEntry("assets/minebot/lang/zh_cn.json");
            assertNotNull(english);
            assertNotNull(chinese);
            var en = StrictJson.readObject(new InputStreamReader(jar.getInputStream(english), UTF_8));
            var zh = StrictJson.readObject(new InputStreamReader(jar.getInputStream(chinese), UTF_8));
            assertEquals(en.keySet(), zh.keySet());
            for (String key : new String[]{"key.minebot.panel", "minebot.join", "minebot.stop", "minebot.model.warning"}) {
                assertFalse(en.get(key).getAsString().isBlank());
                assertNotEquals(en.get(key), zh.get(key));
            }
        }
    }

    @Test void rejectsInvalidSourceDescriptorsEvenWhenPackagedVerbatim() throws IOException {
        Path resources = copyResources();
        Path descriptor = resources.resolve("fabric.mod.json");
        String original = Files.readString(descriptor);
        for (String invalid : new String[] {
                original.replace("\"*\"", "\"server\""),
                original.replace("=${minecraft}", ">=${minecraft}"),
                original.replace("=${minecraft}", TARGET.equals("26.4") ? "=26.4.1" : "=26.4"),
                original.replace(">=${java}", ">=24"),
                original.replace("=${api}", "=0.1"),
                original.replace("=${loader}", "=0.20.0"),
                original.replace("=${carpet}", "=0.1"),
                original.replace("\"dev.minebot.MineBot\"", "\"dev.minebot.BootTest\""),
                original.replace("dev.minebot.client.MineBotClient", "dev.minebot.client.ClientProbe"),
                original.replace("\"dev.minebot.MineBot\"", "\"dev.minebot.MineBot\",\"dev.minebot.MineBot\""),
                original.replace("\"main\":", "\"main\": [], \"main\":")}) {
            assertNotEquals(original, invalid);
            Files.writeString(descriptor, invalid);
            Path jar = Files.copy(MOD, temp.resolve("bad-descriptor.jar"), REPLACE_EXISTING);
            put(jar, "fabric.mod.json", ReleaseTarget.current().expand(invalid));
            assertThrows(IllegalStateException.class, () -> DistributionVerifier.verifyMod(jar, resources), invalid);
        }
    }

    @Test void rejectsDuplicateDescriptorsAndClassesEvenWithIdenticalBytes() throws IOException {
        rejectDuplicate("fabric.mod.json", "fabric.mod.copy");
        rejectDuplicate("dev/minebot/MineBot.class", "dev/minebot/MineBot.clone");
    }

    private void rejectDuplicate(String name, String alias) throws IOException {
        Path jar = Files.copy(MOD, temp.resolve("duplicate.jar"), REPLACE_EXISTING);
        try (var fs = FileSystems.newFileSystem(jar)) {
            Files.copy(fs.getPath(name), fs.getPath(alias));
        }
        // ZIP writers disallow duplicate names. Patch both equal-length headers without touching payloads.
        String archive = new String(Files.readAllBytes(jar), ISO_8859_1);
        Files.write(jar, archive.replace(alias, name).getBytes(ISO_8859_1));
        try (var zip = new ZipFile(jar.toFile())) {
            assertEquals(2, zip.stream().filter(e -> e.getName().equals(name)).count());
        }
        assertThrows(IllegalStateException.class, () -> DistributionVerifier.verify(jar, ADMIN));
    }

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
                "dev/minebot/SessionFixture.class", "dev/minebot/admin/Setup.class", "com/google/gson/Gson.class",
                "dev/minebot/BootTest.class", "dev/minebot/ClientProbe.class", "etc/minebot/api-key"}) {
            Files.copy(MOD, jar, REPLACE_EXISTING);
            put(jar, name, "not production");
            assertThrows(IllegalStateException.class, () -> DistributionVerifier.verify(jar, ADMIN), name);
        }
    }

    @Test void rejectsChangesHiddenUnderExpectedNames() throws IOException {
        Path jar = temp.resolve("mod.jar");
        for (String name : new String[] {"examples/bots.json", "prompts/intent-en.txt", "dev/minebot/MineBot.class",
                "fabric.mod.json", "META-INF/MANIFEST.MF", "assets/minebot/lang/zh_cn.json",
                "dev/minebot/client/MineBotClient.class", "LICENSE-minebot", "minebot.mixins.json"}) {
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
        Path resources = copyResources();
        String config = "{\"enableAI\":true,\"apiKey\":\"fake-test-value\"}";
        Files.writeString(resources.resolve("examples/policy.json"), config);
        put(jar, "examples/policy.json", config);
        assertThrows(IllegalStateException.class, () -> DistributionVerifier.verifyMod(jar, resources));
    }

    private Path copyResources() throws IOException {
        Path source = Path.of("src/main/resources");
        Path resources = temp.resolve("resources");
        try (var files = Files.walk(source)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path copy = resources.resolve(source.relativize(file));
                Files.createDirectories(copy.getParent());
                Files.copy(file, copy);
            }
        }
        return resources;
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
