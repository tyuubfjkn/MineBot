package dev.minebot.release;

import com.google.gson.JsonParser;
import dev.minebot.protocol.StrictJson;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

class DistributionTest {
    private static final Path MOD = Path.of(System.getProperty("minebot.mod"));
    private static final String TARGET = System.getProperty("minebot.target");
    private static final List<String> MODERN = List.of("26.4", "26.4.1", "26.3", "26.2", "26.1.2");
    private static final Path ADMIN = Path.of("admin/build/distributions/minebot-admin.zip");
    @TempDir Path temp;

    @Test void rejectsUnknownTargetsAndMismatchedOutputPaths() throws IOException {
        for (String key : List.of("minebot.target", "minebot.output", "minebot.mod", "minebot.devMod",
                "minebot.reference", "minebot.referenceSha256")) {
            var options = (Properties) System.getProperties().clone();
            ReleaseTarget.read(options);
            options.setProperty(key, key.equals("minebot.target") ? "../26.4" : temp.resolve("other").toString());
            assertThrows(IllegalStateException.class, () -> ReleaseTarget.read(options), key);
        }
    }

    @Test void release262ChecksLanPermissionsWithoutRemapping() throws IOException {
        var target = readUnmappedTarget("26.2");
        assertEquals("0.161.2+26.2", target.api());
        assertEquals("26.2+v260616", target.carpet());
        assertSourceRoots(target);
        checkTargetMixins(target);
    }

    @Test void release2612ChecksExactCarpetAndLanPermissions() throws IOException {
        var target = readUnmappedTarget("26.1.2");
        assertEquals("0.20.1", target.loader());
        assertEquals("0.155.5+26.1.2", target.api());
        assertEquals("26.1+v260402", target.carpet());
        assertSourceRoots(target);
        checkTargetMixins(target);
    }

    @Test void selectsSourcesAndMixinsForEveryModernRelease() throws IOException {
        for (String version : MODERN) {
            var target = readUnmappedTarget(version);
            assertSourceRoots(target);
            checkTargetMixins(target);
        }
    }

    @Test void onlyDefaultReleaseUsesRootBuildDirectory() {
        assertThrows(IllegalStateException.class,
                () -> readUnmappedTarget("26.4", Path.of("targets/26.4/build")));
        assertThrows(IllegalStateException.class,
                () -> readUnmappedTarget("26.4.1", Path.of("build")));
    }

    private static void assertSourceRoots(ReleaseTarget target) {
        String version = target.minecraft();
        String worldTypes = Set.of("1.21.11", "26.1.2").contains(version) ? "through-26.1.2" : "since-26.2";
        String playerActions = Set.of("1.21.11", "26.1.2", "26.2").contains(version)
                ? "through-26.2" : "since-26.3";
        var groups = new ArrayList<String>();
        if (version.equals("1.21.11")) {
            groups.addAll(List.of("classic", playerActions, worldTypes, "legacy"));
        } else {
            assertTrue(MODERN.contains(version), version);
            groups.addAll(List.of("modern", worldTypes, playerActions));
            if (Set.of("26.4", "26.4.1").contains(version)) groups.add("current");
            else groups.addAll(List.of("classic", "mouse-panel"));
            if (Set.of("26.1.2", "26.2").contains(version)) groups.add("26.1-26.2");
            if (version.equals("26.2")) groups.add("26.2");
        }
        var expected = new ArrayList<>(List.of(Path.of("src/main/java")));
        groups.forEach(group -> expected.add(Path.of("src/targets", group, "java")));
        assertEquals(expected, target.sourceRoots(), version);
    }

    @Test void activeReleaseUsesOnlyItsExpectedSourcesAndMixins() throws IOException {
        var active = ReleaseTarget.current();
        assertSourceRoots(active);
        checkTargetMixins(active);
    }

    private static ReleaseTarget readUnmappedTarget(String version) throws IOException {
        Path build = version.equals("26.4") ? Path.of("build") : Path.of("targets", version, "build");
        return readUnmappedTarget(version, build);
    }

    private static ReleaseTarget readUnmappedTarget(String version, Path build) throws IOException {
        Path output = build.toAbsolutePath();
        var options = new Properties();
        options.setProperty("minebot.target", version);
        options.setProperty("minebot.output", output.toString());
        options.setProperty("minebot.mod", output.resolve("libs/minebot.jar").toString());
        options.setProperty("minebot.devMod", options.getProperty("minebot.mod"));
        var target = ReleaseTarget.read(options);
        assertEquals(version, target.minecraft());
        assertEquals(output, target.output());
        assertEquals(25, target.javaVersion());
        assertNull(target.remap());
        return target;
    }

    private static String expectedClientHooks(String target) {
        return switch (target) {
            case "1.21.11" -> """
                    ["HostPacketHook","IntegratedServerHook","IntegratedPermissionsHook","LanCommandGrantHook"]
                    """;
            case "26.2", "26.1.2" -> """
                    ["HostPacketHook","IntegratedServerHook","IntegratedPermissionsHook","LanCommandGrantHook","CompositionAccess"]
                    """;
            case "26.3", "26.4", "26.4.1" -> """
                    ["HostPacketHook","IntegratedServerHook","CompositionAccess"]
                    """;
            default -> throw new AssertionError("Missing client hooks for " + target);
        };
    }

    private static void checkTargetMixins(ReleaseTarget target) throws IOException {
        var hooks = DistributionVerifier.checkMixins(target, Files.readString(target.mixinConfig()));
        var client = hooks.getAsJsonArray("client");
        assertEquals(JsonParser.parseString(expectedClientHooks(target.minecraft())), client);
        if (!target.minecraft().equals("1.21.11")) {
            assertEquals("CompositionAccess", client.remove(client.size() - 1).getAsString());
            assertThrows(IllegalStateException.class, () -> DistributionVerifier.checkMixins(target, hooks.toString()));
        }
        for (String root : List.of("src/main", "src/targets/legacy", "src/targets/26.1-26.2")) {
            Path other = Path.of(root, "resources/minebot.mixins.json");
            if (!other.equals(target.mixinConfig())) {
                String wrongHooks = Files.readString(other);
                assertThrows(IllegalStateException.class, () -> DistributionVerifier.checkMixins(target, wrongHooks), root);
            }
        }
    }

    @Test void legacyRequiresDistinctDevelopmentAndReferenceOutputs() throws IOException {
        Path output = Path.of("targets/1.21.11/build").toAbsolutePath();
        var options = new Properties();
        options.setProperty("minebot.target", "1.21.11");
        options.setProperty("minebot.output", output.toString());
        options.setProperty("minebot.mod", output.resolve("libs/minebot.jar").toString());
        options.setProperty("minebot.devMod", output.resolve("devlibs/minebot-dev.jar").toString());
        options.setProperty("minebot.reference", output.resolve("reference/minebot-reference.jar").toString());
        options.setProperty("minebot.referenceSha256", "a".repeat(64));
        var target = assertDoesNotThrow(() -> ReleaseTarget.read(options));
        assertEquals(21, target.javaVersion());
        assertSourceRoots(target);
        checkTargetMixins(target);
        for (String key : List.of("minebot.devMod", "minebot.reference", "minebot.referenceSha256")) {
            String valid = (String) options.remove(key);
            assertThrows(IllegalStateException.class, () -> ReleaseTarget.read(options), key);
            options.setProperty(key, options.getProperty("minebot.mod"));
            assertThrows(IllegalStateException.class, () -> ReleaseTarget.read(options), key);
            options.setProperty(key, valid);
        }
    }

    @TestFactory List<DynamicTest> checksEveryRemapStage() throws IOException {
        if (!TARGET.equals("1.21.11")) return List.of();
        var target = ReleaseTarget.current();
        var remap = target.remap();
        Path dev = remap.dev();
        Path reference = remap.reference();
        Path resources = Path.of("src/main/resources");
        String manifest = "META-INF/MANIFEST.MF";
        String main = "dev/minebot/MineBot.class";
        var production = DistributionVerifier.production(target, resources);
        return List.of(
                dynamicTest("dev classes and metadata must match the compiler", () -> {
                    for (String name : List.of(main, manifest, "minebot.mixins.json", "fabric.mod.json")) {
                        Path edited = Files.copy(dev, temp.resolve("edited-dev.jar"), REPLACE_EXISTING);
                        put(edited, name, "altered");
                        var input = new ReleaseTarget.Remap(edited, reference, remap.sha256());
                        assertThrows(IllegalStateException.class,
                                () -> DistributionVerifier.verifyRemap(MOD, target, input, production), name);
                    }
                }),
                dynamicTest("dev bytes are not interchangeable with remapped bytes", () -> {
                    Path named = Files.copy(dev, temp.resolve("named.jar"));
                    assertThrows(IllegalStateException.class, () -> DistributionVerifier.verifyMod(named, resources));
                    try (var source = FileSystems.newFileSystem(MOD); var destination = FileSystems.newFileSystem(named)) {
                        Files.copy(source.getPath(manifest), destination.getPath(manifest), REPLACE_EXISTING);
                    }
                    assertThrows(IllegalStateException.class, () -> DistributionVerifier.verifyMod(named, resources));
                    rejectMatchingEdits(named, target, production);
                }),
                dynamicTest("identical resource or metadata edits in both jars", () -> {
                    for (String name : List.of("fabric.mod.json", "minebot.mixins.json", "LICENSE-minebot",
                            "assets/minebot/lang/en_us.json", "examples/bots.json")) {
                        Path edited = Files.copy(reference, temp.resolve("edited-reference.jar"), REPLACE_EXISTING);
                        put(edited, name, "altered");
                        rejectMatchingEdits(edited, target, production);
                    }
                    String original;
                    try (var fs = FileSystems.newFileSystem(reference)) {
                        original = Files.readString(fs.getPath(manifest));
                    }
                    for (String field : List.of("Fabric-Jar-Type: classes", "Fabric-Loom-Mixin-Remap-Type: static",
                            "Fabric-Mapping-Namespace: intermediary", "Fabric-Minecraft-Version: 1.21.11")) {
                        assertTrue(original.contains(field), field);
                        Path edited = Files.copy(reference, temp.resolve("edited-reference.jar"), REPLACE_EXISTING);
                        put(edited, manifest, original.replace(field + "\r\n", ""));
                        rejectMatchingEdits(edited, target, production);
                    }
                }),
                dynamicTest("shared edits cannot mask a missing client or server hook", () -> {
                    for (String hook : List.of("HostPacketHook", "IntegratedServerHook", "IntegratedPermissionsHook",
                            "LanCommandGrantHook", "MovementHook")) {
                        Path edited = Files.copy(reference, temp.resolve("missing-hook.jar"), REPLACE_EXISTING);
                        try (var fs = FileSystems.newFileSystem(edited)) {
                            Files.delete(fs.getPath("dev/minebot/mixin/" + hook + ".class"));
                        }
                        rejectMatchingEdits(edited, target, production);
                    }
                }),
                dynamicTest("duplicates in either remap input", () -> {
                    Path edited = duplicate(dev, main, "dev/minebot/MineBot.clone");
                    var input = new ReleaseTarget.Remap(edited, reference, remap.sha256());
                    assertThrows(IllegalStateException.class,
                            () -> DistributionVerifier.verifyRemap(MOD, target, input, production));
                    rejectMatchingEdits(duplicate(reference, main, "dev/minebot/MineBot.clone"), target, production);
                }),
                dynamicTest("wrong Carpet override in both remaps", () -> {
                    for (String selector : List.of("method_61275", "method_5773")) {
                        Path edited = Files.copy(reference, temp.resolve("wrong-override.jar"), REPLACE_EXISTING);
                        try (var fs = FileSystems.newFileSystem(edited)) {
                            Path file = fs.getPath("dev/minebot/mixin/MovementHook.class");
                            String code = new String(Files.readAllBytes(file), ISO_8859_1);
                            assertTrue(code.contains(selector), selector);
                            String changed = selector.substring(0, selector.length() - 1) + "0";
                            Files.write(file, code.replace(selector, changed).getBytes(ISO_8859_1));
                        }
                        rejectMatchingEdits(edited, target, production);
                    }
                }),
                dynamicTest("preview classes in both jars", () -> {
                    Path edited = Files.copy(reference, temp.resolve("preview.jar"));
                    try (var fs = FileSystems.newFileSystem(edited)) {
                        Path file = fs.getPath(main);
                        byte[] bytes = Files.readAllBytes(file);
                        bytes[4] = bytes[5] = -1;
                        Files.write(file, bytes);
                    }
                    rejectMatchingEdits(edited, target, production);
                }),
                dynamicTest("fresh reference digest detects shared class tampering", () -> {
                    Path edited = Files.copy(reference, temp.resolve("edited-code.jar"));
                    try (var fs = FileSystems.newFileSystem(edited)) {
                        Path file = fs.getPath(main);
                        byte[] bytes = Files.readAllBytes(file);
                        bytes[bytes.length - 1] ^= 1;
                        Files.write(file, bytes);
                    }
                    Path copy = Files.copy(edited, temp.resolve("edited-release.jar"));
                    var input = new ReleaseTarget.Remap(dev, edited, remap.sha256());
                    var failure = assertThrows(IllegalStateException.class,
                            () -> DistributionVerifier.verifyRemap(copy, target, input, production));
                    assertTrue(failure.getMessage().contains("SHA-256"), failure.getMessage());
                }));
    }

    private void rejectMatchingEdits(Path reference, ReleaseTarget target, Map<String, byte[]> production)
            throws IOException, NoSuchAlgorithmException {
        Path release = Files.copy(reference, temp.resolve("same-content.jar"), REPLACE_EXISTING);
        // Exercise the independent structural checks even if a broken remapper emitted the same bad bytes twice.
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(reference)));
        var input = new ReleaseTarget.Remap(target.remap().dev(), reference, digest);
        assertThrows(IllegalStateException.class, () -> DistributionVerifier.verifyRemap(release, target, input, production));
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
        String namespace = TARGET.equals("1.21.11") ? "intermediary" : "official";
        String mapping = "Fabric-Mapping-Namespace: " + namespace;
        for (String invalid : new String[]{
                manifest.replace("Fabric-Minecraft-Version: " + TARGET, "Fabric-Minecraft-Version: " + adjacent),
                manifest.replace(mapping + "\r\n", ""),
                manifest.replace(mapping, "Fabric-Mapping-Namespace: " + (namespace.equals("official") ? "intermediary" : "official")),
                manifest.replace(mapping, mapping + "\r\n" + mapping),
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
        var target = ReleaseTarget.current();
        String mixins = Files.readString(target.mixinConfig());
        Path jar = Files.copy(MOD, temp.resolve("altered-mixins.jar"));
        for (String invalid : new String[]{
                mixins.replace("PlacementHook", "LootHook"),
                mixins.replace("HostPacketHook", "PlacementHook"),
                mixins.replace("true", "false"),
                mixins.replace("defaultRequire\": 1", "defaultRequire\": 0")}) {
            assertNotEquals(mixins, invalid);
            assertThrows(IllegalStateException.class, () -> DistributionVerifier.checkMixins(target, invalid));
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
            assertEquals(JsonParser.parseString(expectedClientHooks(TARGET)), hooks.get("client"));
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
        Path jar = duplicate(MOD, name, alias);
        assertThrows(IllegalStateException.class, () -> DistributionVerifier.verify(jar, ADMIN));
    }

    private Path duplicate(Path source, String name, String alias) throws IOException {
        Path jar = Files.copy(source, temp.resolve("duplicate.jar"), REPLACE_EXISTING);
        try (var fs = FileSystems.newFileSystem(jar)) {
            Files.copy(fs.getPath(name), fs.getPath(alias));
        }
        // ZIP writers disallow duplicate names. Patch both equal-length headers without touching payloads.
        String archive = new String(Files.readAllBytes(jar), ISO_8859_1);
        Files.write(jar, archive.replace(alias, name).getBytes(ISO_8859_1));
        try (var zip = new ZipFile(jar.toFile())) {
            assertEquals(2, zip.stream().filter(e -> e.getName().equals(name)).count());
        }
        return jar;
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
