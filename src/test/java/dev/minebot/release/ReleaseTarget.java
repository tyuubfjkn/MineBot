package dev.minebot.release;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import static dev.minebot.release.DistributionVerifier.require;

/** Derive expectations separately from Gradle's resource generation and output selection. */
record ReleaseTarget(String minecraft, int javaVersion, String loader, String api, String carpet,
                     Path output, Path mod, List<Path> sourceRoots, Remap remap) {
    record Remap(Path dev, Path reference, String sha256) {}

    static ReleaseTarget current() throws IOException {
        return read(System.getProperties());
    }

    static ReleaseTarget read(Properties options) throws IOException {
        String target = options.getProperty("minebot.target", "");
        Path output = switch (target) {
            case "26.4" -> Path.of("build");
            case "26.4.1", "1.21.11", "26.3" -> Path.of("targets", target, "build");
            default -> throw new IllegalStateException("Unsupported release target " + target);
        };
        output = output.toAbsolutePath();
        Path mod = output.resolve("libs/minebot.jar");
        boolean legacy = target.equals("1.21.11");
        int javaVersion = legacy ? 21 : 25;
        checkPath(options, "output", output);
        checkPath(options, "mod", mod);
        Remap remap = null;
        if (legacy) {
            Path dev = output.resolve("devlibs/minebot-dev.jar");
            Path reference = output.resolve("reference/minebot-reference.jar");
            checkPath(options, "devMod", dev);
            checkPath(options, "reference", reference);
            String sha256 = options.getProperty("minebot.referenceSha256", "");
            require(sha256.matches("[0-9a-f]{64}"), "Missing or invalid reference SHA-256");
            remap = new Remap(dev, reference, sha256);
        } else {
            checkPath(options, "devMod", mod);
            require(!options.containsKey("minebot.reference") && !options.containsKey("minebot.referenceSha256"),
                    "Unexpected remap for " + target);
        }
        var lock = new Properties();
        try (var reader = Files.newBufferedReader(Path.of("gradle/targets", target + ".properties"))) {
            lock.load(reader);
        }
        require(target.equals(lock.getProperty("minecraft")) && Integer.toString(javaVersion).equals(lock.getProperty("java")),
                "Wrong game or Java version in lock for " + target);
        require(lock.getProperty("api", "").endsWith("+" + target), "Wrong API version for " + target);
        for (String key : List.of("loader", "api", "carpet")) {
            require(lock.getProperty(key, "").matches("[0-9][0-9a-zA-Z.+-]*"), "Invalid dependency " + key);
            require(lock.getProperty(key + "Sha256", "").matches("[0-9a-f]{64}"), "Invalid digest for " + key);
        }
        if (legacy) {
            for (String key : List.of("clientSha1", "serverSha1", "clientMappingsSha1", "serverMappingsSha1")) {
                require(lock.getProperty(key, "").matches("[0-9a-f]{40}"), "Invalid digest for " + key);
            }
            require(lock.getProperty("intermediarySha256", "").matches("[0-9a-f]{64}"), "Invalid intermediary digest");
        }
        var sources = new java.util.ArrayList<Path>();
        sources.add(Path.of("src/main/java"));
        if (!legacy) sources.add(Path.of("src/targets/modern/java"));
        if (legacy || target.equals("26.3")) sources.add(Path.of("src/targets/classic/java"));
        String variant = legacy ? "legacy" : target.equals("26.3") ? "26.3" : "current";
        sources.add(Path.of("src/targets", variant, "java"));
        return new ReleaseTarget(target, javaVersion, lock.getProperty("loader"), lock.getProperty("api"),
                lock.getProperty("carpet"), output, mod, List.copyOf(sources), remap);
    }

    Path mixinConfig() {
        return Path.of(remap == null ? "src/main/resources" : "src/targets/legacy/resources", "minebot.mixins.json");
    }

    private static void checkPath(Properties options, String property, Path expected) {
        require(expected.equals(Path.of(options.getProperty("minebot." + property, ""))),
                "Unexpected " + property + " for " + options.getProperty("minebot.target"));
    }

    String expand(String template) {
        return template.replace("${version}", System.getProperty("minebot.version"))
                .replace("${minecraft}", minecraft).replace("${java}", Integer.toString(javaVersion))
                .replace("${loader}", loader).replace("${api}", api).replace("${carpet}", carpet);
    }
}
