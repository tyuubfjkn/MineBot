package dev.minebot.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.minebot.bot.BotRegistry.Binding;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.world.level.storage.LevelResource;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** Worker-only. The caller authenticates a local join and serializes opens with world shutdown. */
public final class LocalRegistration {
    static final String DEFAULT_NAME = "MineBot";
    static final String FILE = "local.json";
    private static final int MAX_DOCUMENT_BYTES = 64 * 1024;
    // Deliberately not a valid dimension identifier in an operator's bots.json.
    static final BotRegistry.Camp CAMP = new BotRegistry.Camp("@owner", 0, 0, 0);

    private LocalRegistration() {}

    public static Path open(Path world, UUID owner, String selector) throws IOException {
        world = world.toAbsolutePath().normalize();
        if (owner == null || owner.equals(new UUID(0, 0)) || selector == null
                || world.getFileName() == null || !directory(world)) throw invalid();
        Path dir = world.resolve("minebot");
        Path file = dir.resolve(FILE);
        Path profiles = dir.resolve("profiles.json");
        boolean create = Files.notExists(dir, NOFOLLOW_LINKS);
        if (create && !DEFAULT_NAME.toLowerCase(Locale.ROOT).equals(selector.toLowerCase(Locale.ROOT)))
            throw invalid();
        if (!create && !directory(dir)) throw invalid();
        var document = create ? null : read(file);
        UUID id = create ? UUID.randomUUID() : readId(document);
        var binding = binding(id, owner);
        var expected = document(world.getFileName().toString(), binding);
        checkPlayerDirectories(world, create ? null : binding);
        if (create) {
            if (!BodyIdentity.unused(world, binding)) throw invalid();
            // Exclusive directory creation is the claim. A partial write stays quarantined.
            Files.createDirectory(dir);
            Files.writeString(profiles, profile(id, null).toString(), CREATE_NEW);
            Files.writeString(file, expected.toString(), CREATE_NEW);
        } else {
            // Gson's numeric equality can round fractional values to an integer.
            if (!expected.equals(document)
                    || !expected.get("schema").toString().equals(document.get("schema").toString())
                    || !expected.get("dataVersion").toString().equals(document.get("dataVersion").toString()))
                throw invalid();
            var allowed = Set.of(FILE, "profiles.json", "profiles.lock", binding.body() + ".state");
            try (var contents = Files.newDirectoryStream(dir)) {
                for (Path path : contents) {
                    if (!allowed.contains(path.getFileName().toString())
                            || !Files.isRegularFile(path, NOFOLLOW_LINKS)) throw invalid();
                }
            }
            checkAlias(read(profiles), id, selector);
            if (!new BodySave(world, binding).available()) throw invalid();
        }
        return file;
    }

    private static boolean directory(Path dir) throws IOException {
        return Files.isDirectory(dir, NOFOLLOW_LINKS) && dir.toRealPath().equals(dir.toRealPath(NOFOLLOW_LINKS));
    }

    private static JsonObject read(Path file) throws IOException {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > MAX_DOCUMENT_BYTES) throw invalid();
        return ProfileStore.readObject(file);
    }

    private static UUID readId(JsonObject document) throws IOException {
        var bots = document.get("bots");
        if (bots == null || !bots.isJsonArray() || bots.getAsJsonArray().size() != 1
                || !(bots.getAsJsonArray().get(0) instanceof JsonObject row)) throw invalid();
        UUID id = BotRegistry.parseUuid(BotRegistry.string(row, "id"));
        if (id == null || id.version() != 4 || id.variant() != 2) throw invalid();
        return id;
    }

    private static Binding binding(UUID id, UUID owner) throws IOException {
        UUID body = new UUID((id.getMostSignificantBits() & ~0xf000L) | 0x8000L, id.getLeastSignificantBits());
        String name = "MB-" + id.toString().replace("-", "").substring(0, 13);
        if (owner.equals(id) || owner.equals(body)) throw invalid();
        return new Binding(new BotId(id), owner, body, name, CAMP);
    }

    private static JsonObject document(String world, Binding b) {
        var doc = new JsonObject();
        var version = SharedConstants.getCurrentVersion();
        doc.addProperty("schema", 1);
        doc.addProperty("game", version.id());
        doc.addProperty("dataVersion", version.dataVersion().version());
        var row = new JsonObject();
        row.addProperty("world", world);
        row.addProperty("owner", b.owner().toString());
        row.addProperty("id", b.id().value().toString());
        row.addProperty("body", b.body().toString());
        row.addProperty("name", b.name());
        row.addProperty("camp", CAMP.dimension());
        var bots = new JsonArray();
        bots.add(row);
        doc.add("bots", bots);
        return doc;
    }

    private static JsonObject profile(UUID id, String alias) {
        var row = new JsonObject();
        row.addProperty("id", id.toString());
        row.addProperty("alias", alias);
        row.addProperty("skin", (String) null);
        var rows = new JsonArray();
        rows.add(row);
        var doc = new JsonObject();
        doc.add("profiles", rows);
        return doc;
    }

    /** Match the normalized, JSON-escaped UTF-8 bytes that ProfileStore will persist. */
    static boolean fitsProfile(BotId id, String alias) {
        return alias.length() <= MAX_DOCUMENT_BYTES
                && profile(id.value(), alias).toString().getBytes(StandardCharsets.UTF_8).length <= MAX_DOCUMENT_BYTES;
    }

    private static void checkAlias(JsonObject doc, UUID id, String selector) throws IOException {
        var rows = doc.get("profiles");
        if (rows == null || !rows.isJsonArray() || rows.getAsJsonArray().size() != 1
                || !(rows.getAsJsonArray().get(0) instanceof JsonObject row)) throw invalid();
        String alias = BotRegistry.string(row, "alias");
        if (!profile(id, alias).equals(doc)) throw invalid();
        try {
            String current = alias == null ? DEFAULT_NAME : BotRegistry.alias(alias);
            if (!BotRegistry.key(current).equals(BotRegistry.key(selector))) throw invalid();
        } catch (IllegalArgumentException malformed) {
            throw invalid();
        }
    }

    // Losing the whole minebot directory must not allow a second body beside an orphaned v8 save.
    private static void checkPlayerDirectories(Path world, Binding known) throws IOException {
        for (String directory : List.of(LevelResource.PLAYER_OLD_DATA_DIR.id(), LevelResource.PLAYER_DATA_DIR.id(),
                LevelResource.PLAYER_STATS_DIR.id(), LevelResource.PLAYER_ADVANCEMENTS_DIR.id(), "playerdata")) {
            Path dir = world.resolve(directory);
            if (Files.notExists(dir, NOFOLLOW_LINKS)) continue;
            if (!directory(dir)) throw invalid();
            try (var contents = Files.newDirectoryStream(dir)) {
                for (Path path : contents) {
                    String name = path.getFileName().toString();
                    int dot = name.indexOf('.');
                    if (dot < 0) continue;
                    UUID id = BotRegistry.parseUuid(name.substring(0, dot));
                    // A logout receipt covers the current .dat only. Vanilla may also open the
                    // backup, stats (including legacy name-based stats) and advancements.
                    if (id != null && id.version() == 8) {
                        if (known == null || !id.equals(known.body()) || !Files.isRegularFile(path, NOFOLLOW_LINKS))
                            throw invalid();
                    } else if (known != null && directory.equals(LevelResource.PLAYER_STATS_DIR.id())
                            && name.equalsIgnoreCase(known.name() + ".json")
                            && !Files.isRegularFile(path, NOFOLLOW_LINKS)) throw invalid();
                }
            }
        }
    }

    private static IOException invalid() {
        return new IOException("Local companion unavailable. Check the name, owner and matching world backup.");
    }
}
