package dev.minebot.release;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import static dev.minebot.release.DistributionVerifier.require;

/** Derive expectations separately from Gradle's resource generation and output selection. */
record ReleaseTarget(String minecraft, int javaVersion, String loader, String api, String carpet,
                     Path output, Path mod, List<Path> sourceRoots) {

    static ReleaseTarget current() throws IOException {
        return read(System.getProperties());
    }

    static ReleaseTarget read(Properties options) throws IOException {
        String target = options.getProperty("minebot.target", "");
        Path output = switch (target) {
            case "26.4" -> Path.of("build");
            case "26.4.1" -> Path.of("targets", target, "build");
            default -> throw new IllegalStateException("Unsupported release target " + target);
        };
        output = output.toAbsolutePath();
        Path mod = output.resolve("libs/minebot.jar");
        for (String property : List.of("output", "mod", "devMod")) {
            Path actual = Path.of(options.getProperty("minebot." + property, ""));
            require(actual.equals(property.equals("output") ? output : mod), "Unexpected " + property + " for " + target);
        }
        require(!options.containsKey("minebot.reference"), "Unexpected remap for " + target);
        var lock = new Properties();
        try (var reader = Files.newBufferedReader(Path.of("gradle/targets", target + ".properties"))) {
            lock.load(reader);
        }
        require(target.equals(lock.getProperty("minecraft")) && "25".equals(lock.getProperty("java")),
                "Wrong game or Java version in lock for " + target);
        require(lock.getProperty("api", "").endsWith("+" + target), "Wrong API version for " + target);
        for (String key : List.of("loader", "api", "carpet")) {
            require(lock.getProperty(key, "").matches("[0-9][0-9a-zA-Z.+-]*"), "Invalid dependency " + key);
            require(lock.getProperty(key + "Sha256", "").matches("[0-9a-f]{64}"), "Invalid digest for " + key);
        }
        return new ReleaseTarget(target, 25, lock.getProperty("loader"), lock.getProperty("api"),
                lock.getProperty("carpet"), output, mod, List.of(Path.of("src/main/java")));
    }

    String expand(String template) {
        return template.replace("${version}", System.getProperty("minebot.version"))
                .replace("${minecraft}", minecraft).replace("${java}", Integer.toString(javaVersion))
                .replace("${loader}", loader).replace("${api}", api).replace("${carpet}", carpet);
    }
}
