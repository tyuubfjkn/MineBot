package dev.minebot.release;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import dev.minebot.protocol.StrictJson;
import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.lang.classfile.ClassFile;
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
        Path mod = Path.of("build/libs/minebot.jar");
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
        Map<String, byte[]> production = classes(false);
        String metadata = Files.readString(resources.resolve("fabric.mod.json")).replace("${version}", VERSION);
        JsonObject descriptor;
        try {
            descriptor = StrictJson.readObject(new StringReader(metadata));
        } catch (IOException invalid) {
            throw new IllegalStateException("Invalid Fabric metadata", invalid);
        }
        require(new JsonPrimitive("minebot").equals(descriptor.get("id"))
                && new JsonPrimitive("*").equals(descriptor.get("environment"))
                && new JsonPrimitive(VERSION).equals(descriptor.get("version"))
                && JsonParser.parseString("""
                    {"main":["dev.minebot.MineBot"],"client":["dev.minebot.client.MineBotClient"]}
                    """).equals(descriptor.get("entrypoints"))
                && JsonParser.parseString("[\"minebot.mixins.json\"]").equals(descriptor.get("mixins")),
                "Unexpected universal mod descriptor");
        require(JsonParser.parseString("""
                {"java":">=25","minecraft":"=26.4","fabricloader":"=0.20.1",
                 "fabric-api":"=0.169.4+26.4","carpet":"=26.4.1+v261219"}
                """).equals(descriptor.get("depends")), "Unexpected mod dependencies");
        production.put("fabric.mod.json", metadata.getBytes(UTF_8));
        production.put("LICENSE-minebot", Files.readAllBytes(Path.of("LICENSE")));
        for (String file : List.of("minebot.mixins.json", "prompts/intent-en.txt",
                "assets/minebot/lang/en_us.json", "assets/minebot/lang/zh_cn.json")) {
            production.put(file, Files.readAllBytes(resources.resolve(file)));
        }
        for (String file : EXAMPLES.keySet()) {
            byte[] bytes = Files.readAllBytes(resources.resolve(file));
            require(sha256(bytes).equals(EXAMPLES.get(file)), "Unreviewed example " + file);
            production.put(file, bytes);
        }
        checkArchive(mod, production, MANIFEST);
    }

    private static void verifyAdmin(Path admin) throws IOException {
        // Check the nested program, then require those same bytes at the install path.
        Path program = Path.of("admin/build/libs/admin-" + VERSION + ".jar");
        checkArchive(program, classes(true), MANIFEST);
        Map<String, byte[]> tools = new HashMap<>();
        tools.put("minebot-admin/lib/" + program.getFileName(), Files.readAllBytes(program));
        tools.put("minebot-admin/LICENSE", Files.readAllBytes(Path.of("LICENSE")));
        for (String file : List.of("bin/minebot", "licenses/gson-LICENSE.txt")) {
            tools.put("minebot-admin/" + file, Files.readAllBytes(Path.of("admin", file)));
        }
        checkArchive(admin, tools, GSON);
    }

    private static Map<String, byte[]> classes(boolean admin) throws IOException {
        Path module = Path.of(admin ? "admin" : ".");
        Path output = module.resolve("build/classes/java/main");
        Map<String, byte[]> expected = new HashMap<>();
        try (var files = Files.walk(output)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String name = output.relativize(file).toString().replace(File.separatorChar, '/');
                byte[] bytes = Files.readAllBytes(file);
                String type = ClassFile.of().parse(bytes).thisClass().asInternalName();
                boolean shared = type.startsWith("dev/minebot/protocol/");
                Path sources = shared ? Path.of("shared/src/main/java") : module.resolve("src/main/java");
                String source = type.split("\\$", 2)[0] + ".java";
                require(name.equals(type + ".class") && type.startsWith("dev/minebot/")
                        && (shared || type.startsWith("dev/minebot/admin/") == admin)
                        && Files.isRegularFile(sources.resolve(source)), "Unexpected compiled class " + name);
                expected.put(name, bytes);
            }
        }
        require(expected.containsKey(admin ? "dev/minebot/admin/Setup.class" : "dev/minebot/MineBot.class"),
                "Missing application entrypoint");
        if (!admin) {
            for (String type : List.of("MineBotClient", "PanelConnection", "MineBotScreen", "ModelScreen", "SecretField")) {
                require(expected.containsKey("dev/minebot/client/" + type + ".class"), "Missing client class " + type);
            }
        }
        for (String type : List.of("ChatReply", "ProviderPair", "StrictJson")) {
            require(expected.containsKey("dev/minebot/protocol/" + type + ".class"), "Missing shared class " + type);
        }
        return expected;
    }

    private static void checkArchive(Path path, Map<String, byte[]> expected, String dependency) throws IOException {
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
                        String manifest = new String(bytes, UTF_8);
                        require(manifest.startsWith("Manifest-Version: 1.0\r\n") && manifest.lines().skip(1)
                                .allMatch(DistributionVerifier::allowedMetadata),
                                "Unexpected manifest");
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

    private static boolean allowedMetadata(String line) {
        return line.isEmpty() || line.equals("Fabric-Mapping-Namespace: official")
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

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
