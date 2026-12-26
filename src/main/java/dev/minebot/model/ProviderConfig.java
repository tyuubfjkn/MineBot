package dev.minebot.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.minebot.bot.ProfileStore;
import dev.minebot.protocol.ProviderPair;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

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

    static ProviderPair load(Path directory) throws IOException {
        return ProviderPair.load(directory);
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
