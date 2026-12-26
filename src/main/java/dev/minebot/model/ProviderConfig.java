package dev.minebot.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.minebot.bot.ProfileStore;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** A startup snapshot. Only the administrator's matching pair can construct an authenticated request. */
final class ProviderConfig {
    record Policy(Set<UUID> administrators, Set<UUID> players, int concurrent, int daily,
                  int tokens, int connectMs, int responseMs) {
        static Policy load(Path file) {
            Set<UUID> admins = Set.of();
            try {
                var json = ProfileStore.readObject(file);
                if (json.has("administrators")) admins = identities(json.get("administrators"));
                if (flag(json, "enableAI")) {
                    var players = identities(json.get("allowedPlayers"));
                    if (!players.isEmpty())
                        return new Policy(admins, players, positive(json, "maxConcurrentRequests"),
                                positive(json, "dailyRequestLimit"), positive(json, "maxOutputTokens"),
                                json.has("connectTimeoutMs") ? positive(json, "connectTimeoutMs") : 5000,
                                json.has("noResponseTimeoutMs") ? positive(json, "noResponseTimeoutMs") : 60000);
                }
            } catch (IOException | RuntimeException ignored) {
                // Invalid or absent model policy must not disable local commands.
            }
            return new Policy(admins, Set.of(), 0, 0, 0, 5000, 60000);
        }

        private static Set<UUID> identities(JsonElement list) {
            var ids = new HashSet<UUID>();
            for (var entry : list.getAsJsonArray()) ids.add(uuid(text(entry)));
            return Set.copyOf(ids);
        }

        private static int positive(JsonObject json, String key) {
            var n = json.getAsJsonPrimitive(key);
            if (!n.isNumber() || !n.getAsString().matches("[1-9][0-9]{0,9}"))
                throw new IllegalArgumentException();
            return Integer.parseInt(n.getAsString());
        }
    }

    private final URI endpoint;
    private final String key;
    final String model;
    final boolean verified;

    private ProviderConfig(URI endpoint, String key, String model, boolean verified) {
        this.endpoint = endpoint;
        this.key = key;
        this.model = model;
        this.verified = verified;
    }

    static ProviderConfig load(Path directory) throws IOException {
        var file = directory.resolve("provider.json");
        var secret = directory.resolve("api-key");
        if (!directory.isAbsolute() || !Files.isDirectory(directory, NOFOLLOW_LINKS)
                || !Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > 16384
                || !Files.isRegularFile(secret, NOFOLLOW_LINKS) || Files.size(secret) > 4134)
            throw new IOException();
        var json = ProfileStore.readObject(file);
        if (!json.keySet().equals(Set.of("id", "endpoint", "model", "verified"))) throw new IOException();
        String id = uuid(text(json.get("id"))).toString();
        var uri = URI.create(text(json.get("endpoint")));
        var model = text(json.get("model"));
        // Match the standalone setup tool. Never complete or rewrite a provider URL.
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getPort() == 0
                || uri.getPort() > 65535 || !uri.toString().matches("[!-~]{1,2048}")
                || !model.matches("[A-Za-z0-9._:/-]{1,256}")) throw new IOException();
        var fields = Files.readString(secret).split("\n", -1);
        if (fields.length != 3 || !fields[0].equals(id) || !fields[1].matches("[!-~]{1,4096}")
                || !fields[2].isEmpty()) throw new IOException();
        return new ProviderConfig(uri, fields[1], model, flag(json, "verified"));
    }

    HttpRequest.Builder request() {
        return HttpRequest.newBuilder(endpoint).header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json");
    }

    private static UUID uuid(String raw) {
        UUID id = UUID.fromString(raw);
        if (!id.toString().equalsIgnoreCase(raw) || id.equals(new UUID(0, 0))) throw new IllegalArgumentException();
        return id;
    }

    private static String text(JsonElement value) {
        if (!value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException();
        return value.getAsString();
    }

    private static boolean flag(JsonObject json, String key) {
        var value = json.getAsJsonPrimitive(key);
        if (!value.isBoolean()) throw new IllegalArgumentException();
        return value.getAsBoolean();
    }
}
