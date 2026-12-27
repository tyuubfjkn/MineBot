package dev.minebot.release;

import java.io.File;
import java.io.IOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import static dev.minebot.release.DistributionVerifier.require;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Accept only classes corresponding to one source in the selected production roots. */
final class ProductionClasses {
    private static final Path SHARED = Path.of("shared/src/main/java");

    static Map<String, byte[]> mod(ReleaseTarget target) throws IOException {
        var classes = collect(target.output(), target.javaVersion(), target.sourceRoots(), false);
        require(classes.containsKey("dev/minebot/MineBot.class"), "Missing application entrypoint");
        for (String type : List.of("MineBotClient", "PanelConnection", "MineBotScreen", "ModelScreen", "SecretField")) {
            require(classes.containsKey("dev/minebot/client/" + type + ".class"), "Missing client class " + type);
        }
        return classes;
    }

    static Map<String, byte[]> admin() throws IOException {
        var classes = collect(Path.of("admin/build"), 25, List.of(Path.of("admin/src/main/java")), true);
        require(classes.containsKey("dev/minebot/admin/Setup.class"), "Missing admin entrypoint");
        return classes;
    }

    private static Map<String, byte[]> collect(Path build, int javaVersion, List<Path> roots, boolean admin)
            throws IOException {
        Set<String> sources = new HashSet<>();
        for (Path root : roots) addSources(sources, root, false, admin);
        addSources(sources, SHARED, true, admin);
        Path output = build.resolve("classes/java/main");
        Map<String, byte[]> expected = new HashMap<>();
        try (var files = Files.walk(output)) {
            for (Path file : files.filter(p -> Files.isRegularFile(p, NOFOLLOW_LINKS)).toList()) {
                String name = relative(output, file);
                byte[] bytes = Files.readAllBytes(file);
                checkClass(name, bytes, javaVersion, sources);
                require(expected.put(name, bytes) == null, "Duplicate compiled class " + name);
            }
        }
        for (String source : sources) {
            require(expected.containsKey(source + ".class"), "Missing compiled class " + source);
        }
        for (String type : List.of("ChatReply", "ProviderPair", "StrictJson")) {
            require(expected.containsKey("dev/minebot/protocol/" + type + ".class"), "Missing shared class " + type);
        }
        return expected;
    }

    static void addSources(Set<String> sources, Path root, boolean shared, boolean admin) throws IOException {
        try (var files = Files.walk(root)) {
            for (Path file : files.filter(p -> Files.isRegularFile(p, NOFOLLOW_LINKS))
                    .filter(p -> p.toString().endsWith(".java")).toList()) {
                String name = relative(root, file);
                require(name.startsWith("dev/minebot/") && name.startsWith("dev/minebot/protocol/") == shared
                        && (shared || name.startsWith("dev/minebot/admin/") == admin), "Unexpected source " + file);
                require(sources.add(name.substring(0, name.length() - ".java".length())), "Duplicate source " + name);
            }
        }
    }

    static void checkClass(String name, byte[] bytes, int javaVersion, Set<String> sources) {
        var model = checkIdentity(name, bytes, javaVersion);
        require(sources.contains(model.thisClass().asInternalName().split("\\$", 2)[0]), "Unexpected source for " + name);
    }

    static ClassModel checkIdentity(String name, byte[] bytes, int javaVersion) {
        ClassModel model;
        try {
            model = ClassFile.of().parse(bytes);
        } catch (IllegalArgumentException malformed) {
            throw new IllegalStateException("Invalid class " + name, malformed);
        }
        require(model.majorVersion() == javaVersion + 44 && model.minorVersion() == 0,
                "Wrong Java version or preview class " + name);
        String type = model.thisClass().asInternalName();
        String source = type.split("\\$", 2)[0];
        String file = source.substring(source.lastIndexOf('/') + 1) + ".java";
        require(name.equals(type + ".class")
                && model.findAttribute(Attributes.sourceFile()).map(a -> a.sourceFile().equalsString(file)).orElse(false),
                "Unexpected compiled class " + name);
        return model;
    }

    private static String relative(Path root, Path file) {
        return root.relativize(file).toString().replace(File.separatorChar, '/');
    }
}
