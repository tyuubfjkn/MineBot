package dev.minebot.release;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.minebot.protocol.StrictJson;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.zip.ZipFile;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Runs only in the build. Accept production bytes, not arbitrary files with plausible names. */
final class DistributionVerifier {
    private static final String VERSION = System.getProperty("minebot.version");
    private static final String MANIFEST = "META-INF/MANIFEST.MF";
    private static final String GSON = "minebot-admin/lib/gson-2.15.0.jar";
    private static final String GSON_SHA256 = "96d3dd843dc2911de01cdabcd50064cb9e860353102a0a78c96fd833d396fc7d";
    // Even a local edit to the source samples must not distribute an operator's settings.
    // Review new defaults before updating these digests. The repository enforces LF.
    private static final Map<String, String> EXAMPLES = Map.of(
            "examples/bots.json", "3a5d32dbbb866ceeb50d6b2aecebac7db1649fc8533829f15aa4bfabcae6bdc3",
            "examples/policy.json", "be4b81936679aa55fd09f61ba2553226d75a35315ea7d42f7a62bc1871e0ae8e",
            "examples/skins.json", "5d0b7c8ab84039ecb166d982016196691bcf889e629ce27511a0904bf450fe7f");

    public static void main(String[] args) throws IOException {
        Path mod = ReleaseTarget.current().mod();
        Path admin = Path.of("admin/build/distributions/minebot-admin.zip");
        verify(mod, admin);
        for (Path file : List.of(mod, admin)) {
            System.out.println(sha256(Files.readAllBytes(file)) + "  " + file);
        }
    }

    static void verify(Path mod, Path admin) throws IOException {
        verifyMod(mod, Path.of("src/main/resources"));
        verifyAdmin(admin);
    }

    static void verifyMod(Path mod, Path resources) throws IOException {
        ReleaseTarget target = ReleaseTarget.current();
        Map<String, byte[]> production = ProductionClasses.mod(target);
        String metadata = target.expand(Files.readString(resources.resolve("fabric.mod.json")));
        JsonObject descriptor = parse(metadata);
        require(JsonParser.parseString("""
                {
                  "schemaVersion":1, "id":"minebot", "version":"%s", "name":"MineBot", "license":"MIT",
                  "environment":"*", "mixins":["minebot.mixins.json"],
                  "entrypoints":{"main":["dev.minebot.MineBot"],"client":["dev.minebot.client.MineBotClient"]},
                  "depends":{"java":">=%d","minecraft":"=%s","fabricloader":"=%s","fabric-api":"=%s","carpet":"=%s"}
                }
                """.formatted(VERSION, target.javaVersion(), target.minecraft(), target.loader(), target.api(),
                        target.carpet())).equals(descriptor), "Unexpected universal mod descriptor");
        production.put("fabric.mod.json", metadata.getBytes(UTF_8));

        String mixins = Files.readString(resources.resolve("minebot.mixins.json"));
        JsonObject hooks = parse(mixins);
        require(JsonParser.parseString("""
                {
                  "required":true, "package":"dev.minebot.mixin", "injectors":{"defaultRequire":1},
                  "mixins":["CachedProfiles","CachedIdentity","ListenerConnection","PlayerCommandGuard",
                            "PlayerSaveHook","PlayerRemovalHook","WorldSpawnHook","DigCancellationHook","LootHook",
                            "PickupHook","MovementHook","EquipmentBlockHook","DisplaySettings","DisplayText",
                            "BlockWriteHook","BlockUseHook","PlacementHook"],
                  "client":["HostPacketHook","IntegratedServerHook"]
                }
                """).equals(hooks), "Unexpected Mixin configuration");
        for (String group : List.of("mixins", "client")) {
            for (var hook : hooks.getAsJsonArray(group)) {
                require(production.containsKey("dev/minebot/mixin/" + hook.getAsString() + ".class"), "Missing " + hook);
            }
        }
        production.put("minebot.mixins.json", mixins.getBytes(UTF_8));
        production.put("LICENSE-minebot", Files.readAllBytes(Path.of("LICENSE")));
        for (String file : List.of("prompts/intent-en.txt", "assets/minebot/lang/en_us.json",
                "assets/minebot/lang/zh_cn.json")) {
            production.put(file, Files.readAllBytes(resources.resolve(file)));
        }
        for (String file : EXAMPLES.keySet()) {
            byte[] bytes = Files.readAllBytes(resources.resolve(file));
            require(sha256(bytes).equals(EXAMPLES.get(file)), "Unreviewed example " + file);
            production.put(file, bytes);
        }
        checkArchive(mod, production, MANIFEST, target);
    }

    private static JsonObject parse(String json) {
        try {
            return StrictJson.readObject(new StringReader(json));
        } catch (IOException invalid) {
            throw new IllegalStateException("Invalid Fabric metadata", invalid);
        }
    }

    private static void verifyAdmin(Path admin) throws IOException {
        // Check the nested program, then require those same bytes at the install path.
        Path program = Path.of("admin/build/libs/admin-" + VERSION + ".jar");
        checkArchive(program, ProductionClasses.admin(), MANIFEST, null);
        Map<String, byte[]> tools = new HashMap<>();
        tools.put("minebot-admin/lib/" + program.getFileName(), Files.readAllBytes(program));
        tools.put("minebot-admin/LICENSE", Files.readAllBytes(Path.of("LICENSE")));
        for (String file : List.of("bin/minebot", "licenses/gson-LICENSE.txt")) {
            tools.put("minebot-admin/" + file, Files.readAllBytes(Path.of("admin", file)));
        }
        checkArchive(admin, tools, GSON, null);
    }

    private static void checkArchive(Path path, Map<String, byte[]> expected, String dependency,
                                     ReleaseTarget target) throws IOException {
        Set<String> missing = new HashSet<>(expected.keySet());
        missing.add(dependency);
        Set<String> dirs = new HashSet<>();
        for (String file : missing) {
            for (int i = file.indexOf('/'); i >= 0; i = file.indexOf('/', i + 1)) dirs.add(file.substring(0, i + 1));
        }
        try (var zip = new ZipFile(path.toFile())) {
            for (var entry : Collections.list(zip.entries())) {
                String name = entry.getName();
                if (entry.isDirectory()) {
                    require(dirs.remove(name) && entry.getSize() == 0, "Unexpected directory " + name);
                    continue;
                }
                require(missing.remove(name), "Unexpected or duplicate file " + name);
                try (var input = zip.getInputStream(entry)) {
                    byte[] bytes = input.readAllBytes();
                    if (name.equals(MANIFEST)) {
                        checkManifest(new String(bytes, UTF_8), target);
                    } else if (name.equals(GSON)) {
                        require(sha256(bytes).equals(GSON_SHA256), "Gson SHA-256 mismatch");
                    } else {
                        require(Arrays.equals(bytes, expected.get(name)), "Altered file " + name);
                    }
                }
            }
        }
        require(missing.isEmpty(), "Missing required files " + missing);
    }

    private static void checkManifest(String manifest, ReleaseTarget target) {
        String header = "Manifest-Version: 1.0\r\n";
        if (target == null) {
            require(manifest.equals(header + "\r\n"), "Unexpected admin manifest");
            return;
        }
        require(manifest.startsWith(header) && manifest.endsWith("\r\n\r\n"), "Unexpected manifest");
        Map<String, String> attributes = new HashMap<>();
        for (String line : manifest.substring(header.length(), manifest.length() - 2).lines().toList()) {
            require(allowedMetadata(line), "Unexpected manifest entry");
            String[] pair = line.split(": ", 2);
            require(attributes.put(pair[0], pair[1]) == null, "Duplicate manifest key " + pair[0]);
        }
        require("official".equals(attributes.get("Fabric-Mapping-Namespace"))
                && target.minecraft().equals(attributes.get("Fabric-Minecraft-Version"))
                && target.loader().equals(attributes.get("Fabric-Loader-Version")), "Wrong runtime manifest");
    }

    private static boolean allowedMetadata(String line) {
        return line.equals("Fabric-Mapping-Namespace: official")
                || line.equals("Fabric-Mixin-Group: net.fabricmc")
                || line.matches("Fabric-(Gradle|Loom|Minecraft|Tiny-Remapper|Loader|Mixin|Mixin-Compile-Extensions)"
                        + "-Version: [0-9.]+(\\+mixin\\.[0-9.]+)?");
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
