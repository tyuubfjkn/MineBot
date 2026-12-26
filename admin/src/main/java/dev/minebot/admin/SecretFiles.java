package dev.minebot.admin;

import com.google.gson.JsonObject;
import com.sun.security.auth.module.UnixSystem;

import java.io.IOException;
import java.net.URI;
import java.nio.CharBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.COPY_ATTRIBUTES;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

public final class SecretFiles {
    static final Path SYSTEM = Path.of("/etc/minebot");
    private record Directory(GroupPrincipal group, boolean privateStage) {}
    private record Temporary(Path path) implements AutoCloseable {
        public void close() throws IOException { Files.deleteIfExists(path); }
    }

    static void validateTarget(URI uri, String model) {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getPort() == 0
                || uri.getPort() > 65535 || !uri.toString().matches("[!-~]{1,2048}")
                || model == null || !model.matches("[A-Za-z0-9._:/-]{1,256}")) {
            throw new IllegalArgumentException();
        }
    }

    static void validateKey(char[] key) {
        if (key == null || key.length == 0 || key.length > 4096) throw new IllegalArgumentException();
        for (char c : key) if (c < '!' || c > '~') throw new IllegalArgumentException();
    }

    public static void install(Path root, URI endpoint, String model, char[] key) throws IOException {
        install(root, endpoint, model, key, null);
    }

    static void install(Path root, URI endpoint, String model, char[] key, Setup.Probe probe) throws IOException {
        validateTarget(endpoint, model);
        validateKey(key);
        Directory directory = inspect(root);
        try (var lock = new Temporary(Files.createFile(root.resolve(".setup.lock")))) {
            checkPrevious(root, directory, endpoint, key);
            if (probe != null) Setup.verify(probe, endpoint, model, key);
            String id = UUID.randomUUID().toString();
            String provider = Setup.JSON.toJson(Map.of("id", id, "endpoint", endpoint.toString(),
                    "model", model, "verified", probe != null));
            try (var secret = new Temporary(Files.createTempFile(root, ".key-", ".tmp"));
                 var config = new Temporary(Files.createTempFile(root, ".provider-", ".tmp"))) {
                try (var writer = Files.newBufferedWriter(secret.path)) {
                    writer.write(id + "\n");
                    writer.write(key);
                    writer.write('\n');
                }
                Files.writeString(config.path, provider + "\n");
                if (directory.group != null) {
                    protect(secret.path, directory.group);
                    protect(config.path, directory.group);
                }
                if (directory.privateStage) {
                    Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwxr-x---"));
                }
                try {
                    replace(root, secret.path, config.path);
                } catch (IOException | RuntimeException failure) {
                    if (directory.privateStage) {
                        Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwx------"));
                    }
                    throw failure;
                }
            }
        }
    }

    private static Directory inspect(Path root) throws IOException {
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) throw new IOException();
        if (!root.getFileSystem().supportedFileAttributeViews().contains("unix")) {
            if (root.equals(SYSTEM)) throw new IOException();
            return new Directory(null, false);
        }
        if (!root.equals(root.toRealPath())) throw new IOException();
        var user = new UnixSystem();
        var view = Files.getFileAttributeView(root, PosixFileAttributeView.class, NOFOLLOW_LINKS);
        var group = view.readAttributes().group();
        if ((int) Files.getAttribute(root, "unix:uid") != user.getUid()) throw new IOException();
        if (root.equals(SYSTEM)) {
            if (user.getUid() != 0 || !group.getName().equals("minebot")) throw new IOException();
        } else if ((int) Files.getAttribute(root, "unix:gid") != user.getGid()) {
            throw new IOException();
        }
        int mode = (int) Files.getAttribute(root, "unix:mode") & 07777;
        if (mode != 0750 && (root.equals(SYSTEM) || mode != 0700)) throw new IOException();
        return new Directory(group, mode == 0700);
    }

    private static void protect(Path file, GroupPrincipal group) throws IOException {
        var view = Files.getFileAttributeView(file, PosixFileAttributeView.class, NOFOLLOW_LINKS);
        view.setGroup(group);
        view.setPermissions(PosixFilePermissions.fromString("rw-r-----"));
    }

    private static void checkPrevious(Path root, Directory directory, URI endpoint, char[] key) throws IOException {
        var allowed = directory.privateStage ? Set.of(".setup.lock") : Set.of(".setup.lock", "provider.json", "api-key");
        try (var entries = Files.list(root)) {
            if (entries.anyMatch(path -> !allowed.contains(path.getFileName().toString()))) throw new IOException();
        }
        Path config = root.resolve("provider.json");
        Path secret = root.resolve("api-key");
        if (Files.notExists(config, NOFOLLOW_LINKS) && Files.notExists(secret, NOFOLLOW_LINKS)) return;
        for (Path path : new Path[]{config, secret}) {
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) > 16384) throw new IOException();
            if (directory.group != null) {
                var attrs = Files.getFileAttributeView(path, PosixFileAttributeView.class).readAttributes();
                if (!attrs.owner().equals(Files.getOwner(root)) || !attrs.group().equals(directory.group)
                        || ((int) Files.getAttribute(path, "unix:mode") & 07777) != 0640
                        || (int) Files.getAttribute(path, "unix:nlink") != 1) throw new IOException();
            }
        }
        var provider = Setup.JSON.fromJson(Files.readString(config), JsonObject.class);
        var lines = Files.readAllLines(secret);
        if (lines.size() != 2 || !UUID.fromString(lines.getFirst()).toString().equals(lines.getFirst())
                || !lines.getFirst().equals(provider.get("id").getAsString())) throw new IOException();
        var previous = URI.create(provider.get("endpoint").getAsString());
        validateTarget(previous, provider.get("model").getAsString());
        validateKey(lines.getLast().toCharArray());
        if (!previous.equals(endpoint) && lines.getLast().contentEquals(CharBuffer.wrap(key))) {
            throw new IllegalArgumentException();
        }
    }

    // The key changes first. Readers must reject a pair with unequal IDs until the second rename.
    static void replace(Path root, Path secret, Path config) throws IOException {
        Path target = root.resolve("api-key");
        Path rollback = Files.exists(target, NOFOLLOW_LINKS)
                ? Files.copy(target, root.resolve(".previous-" + UUID.randomUUID()), COPY_ATTRIBUTES) : null;
        boolean replaced = false;
        try {
            Files.move(secret, target, ATOMIC_MOVE, REPLACE_EXISTING);
            replaced = true;
            Files.move(config, root.resolve("provider.json"), ATOMIC_MOVE, REPLACE_EXISTING);
        } catch (IOException | RuntimeException failure) {
            if (replaced) {
                if (rollback == null) Files.delete(target);
                else Files.move(rollback, target, ATOMIC_MOVE, REPLACE_EXISTING);
            } else if (rollback != null) {
                Files.delete(rollback);
            }
            throw failure;
        }
        if (rollback != null) Files.delete(rollback);
    }
}
