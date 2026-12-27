package dev.minebot.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.minebot.bot.BotRegistry.Binding;
import dev.minebot.bot.ProfileStore.Profile;
import dev.minebot.compat.WorldApi;
import dev.minebot.skin.SkinCatalog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.SharedConstants;
import net.minecraft.world.level.storage.LevelResource;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** All filesystem access is worker-only. The caller authenticates the host and serializes world opens. */
public final class LocalRegistration {
    static final String DEFAULT_NAME = "MineBot";
    private static final String SECOND_NAME = "Nova";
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
        if (Files.notExists(dir, NOFOLLOW_LINKS)) {
            if (!DEFAULT_NAME.toLowerCase(Locale.ROOT).equals(selector.toLowerCase(Locale.ROOT))) throw invalid();
            var first = binding(UUID.randomUUID(), owner, DEFAULT_NAME);
            checkPlayerDirectories(world, List.of());
            if (!BodyIdentity.unused(world, first)) throw invalid();
            // Exclusive directory creation is the claim. A partial write stays quarantined.
            Files.createDirectory(dir);
            var rows = new JsonArray();
            rows.add(ProfileStore.row(first.id(), new Profile(null, null)));
            Files.writeString(profiles, ProfileStore.document(rows).toString(), CREATE_NEW);
            Files.writeString(file, document(world, List.of(first)).toString(), CREATE_NEW);
        } else {
            var saved = inspect(world);
            boolean found = false;
            for (var b : saved.bindings()) {
                if (!owner.equals(b.owner()) || !new BodySave(world, b).available()) throw invalid();
                String alias = saved.profiles().get(b.id()).alias();
                String name = alias == null ? b.defaultName() : alias;
                found |= BotRegistry.key(name).equals(BotRegistry.key(selector));
            }
            if (!found) throw invalid();
        }
        return file;
    }

    private record Snapshot(List<Binding> bindings, Map<BotId, Profile> profiles) {}

    /** Revalidate the exact registration and its profiles under the world writer lock. */
    static List<Binding> load(Path file, String key, ProfileStore profiles) throws IOException {
        file = file.toAbsolutePath().normalize();
        var world = file.getParent().getParent();
        if (!key.equals(world.getFileName().toString())) throw invalid();
        var saved = inspect(world);
        profiles.bindLocal(file, saved.bindings(), saved.profiles());
        return saved.bindings();
    }

    private static Snapshot inspect(Path world) throws IOException {
        Path dir = world.resolve("minebot");
        if (!directory(world) || !directory(dir)) throw invalid();
        var bindings = readBindings(world, read(dir.resolve(FILE)));
        var allowed = new HashSet<>(Set.of(FILE, "profiles.json", "profiles.lock"));
        for (var b : bindings) allowed.add(b.body() + ".state");
        try (var contents = Files.newDirectoryStream(dir)) {
            for (Path path : contents) {
                if (!allowed.contains(path.getFileName().toString())
                        || !Files.isRegularFile(path, NOFOLLOW_LINKS)) throw invalid();
            }
        }
        checkPlayerDirectories(world, bindings);
        return new Snapshot(bindings, readProfiles(read(dir.resolve("profiles.json")), bindings));
    }

    /** A previous failed append or external repair must not be undone by a queued nickname or skin edit. */
    static void requireUnchanged(Path file, List<Binding> bindings, JsonObject profiles) throws IOException {
        var dir = file.toAbsolutePath().normalize().getParent();
        var world = dir.getParent();
        if (!directory(world) || !directory(dir)
                || !readBindings(world, read(dir.resolve(FILE))).equals(bindings)
                || !read(file).equals(profiles)) throw invalid();
    }

    private static boolean directory(Path dir) throws IOException {
        return Files.isDirectory(dir, NOFOLLOW_LINKS) && dir.toRealPath().equals(dir.toRealPath(NOFOLLOW_LINKS));
    }

    private static JsonObject read(Path file) throws IOException {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > MAX_DOCUMENT_BYTES) throw invalid();
        return ProfileStore.readObject(file);
    }

    private static List<Binding> readBindings(Path world, JsonObject doc) throws IOException {
        if (!(doc.get("bots") instanceof JsonArray bots) || bots.isEmpty() || bots.size() > 2) throw invalid();
        var bindings = new ArrayList<Binding>();
        for (var element : bots) {
            if (!(element instanceof JsonObject row)) throw invalid();
            UUID id = BotRegistry.parseUuid(BotRegistry.string(row, "id"));
            UUID owner = BotRegistry.parseUuid(BotRegistry.string(row, "owner"));
            if (id == null || id.version() != 4 || id.variant() != 2 || owner == null
                    || !bindings.isEmpty() && !owner.equals(bindings.getFirst().owner())) throw invalid();
            bindings.add(binding(id, owner, bindings.isEmpty() ? DEFAULT_NAME : SECOND_NAME));
        }
        var expected = document(world, bindings);
        // Gson's numeric equality can round fractional values to an integer.
        if (!expected.equals(doc)
                || !expected.get("schema").toString().equals(doc.get("schema").toString())
                || !expected.get("dataVersion").toString().equals(doc.get("dataVersion").toString())) throw invalid();
        return List.copyOf(bindings);
    }

    private static Binding binding(UUID id, UUID owner, String defaultName) throws IOException {
        UUID body = new UUID((id.getMostSignificantBits() & ~0xf000L) | 0x8000L, id.getLeastSignificantBits());
        String name = "MB-" + id.toString().replace("-", "").substring(0, 13);
        if (owner.equals(id) || owner.equals(body)) throw invalid();
        return new Binding(new BotId(id), owner, body, name, CAMP, defaultName);
    }

    static Binding second(UUID owner) {
        try {
            return binding(UUID.randomUUID(), owner, SECOND_NAME);
        } catch (IOException collision) {
            throw new IllegalArgumentException("Identity conflict", collision);
        }
    }

    /** Serialized on the profile writer. The first body may be ACTIVE. Never inspect or claim it. */
    static void append(Path world, List<Binding> pair, Map<BotId, Profile> proposed) throws IOException {
        var first = pair.getFirst();
        var next = pair.getLast();
        var expected = new Snapshot(List.of(first), Map.of(first.id(), proposed.get(first.id())));
        if (!inspect(world).equals(expected) || !BodyIdentity.unused(world, next)) throw invalid();
        var dir = world.resolve("minebot");
        var rows = new JsonArray();
        for (var b : pair) rows.add(ProfileStore.row(b.id(), proposed.get(b.id())));
        // The registration is the commit point. A crash in between leaves a surplus profile,
        // which cannot be distinguished from a lost registration. Quarantine it on next open.
        ProfileStore.replace(dir.resolve("profiles.json"), ProfileStore.document(rows));
        ProfileStore.replace(dir.resolve(FILE), document(world, pair));
    }

    private static JsonObject document(Path world, List<Binding> bindings) {
        var doc = new JsonObject();
        var version = SharedConstants.getCurrentVersion();
        doc.addProperty("schema", 1);
        doc.addProperty("game", version.id());
        doc.addProperty("dataVersion", version.dataVersion().version());
        var bots = new JsonArray();
        for (Binding b : bindings) {
            var row = new JsonObject();
            row.addProperty("world", world.getFileName().toString());
            row.addProperty("owner", b.owner().toString());
            row.addProperty("id", b.id().value().toString());
            row.addProperty("body", b.body().toString());
            row.addProperty("name", b.name());
            row.addProperty("camp", CAMP.dimension());
            if (b.defaultName().equals(SECOND_NAME)) row.addProperty("default", SECOND_NAME);
            bots.add(row);
        }
        doc.add("bots", bots);
        return doc;
    }

    private static Map<BotId, Profile> readProfiles(JsonObject doc, List<Binding> bindings) throws IOException {
        if (doc.size() != 1 || !(doc.get("profiles") instanceof JsonArray rows)
                || rows.size() != bindings.size()) throw invalid();
        var profiles = new HashMap<BotId, Profile>();
        try {
            for (var element : rows) {
                if (!(element instanceof JsonObject row)) throw invalid();
                UUID uuid = BotRegistry.parseUuid(BotRegistry.string(row, "id"));
                if (uuid == null) throw invalid();
                var id = new BotId(uuid);
                var profile = ProfileStore.localProfile(row);
                if (!row.equals(ProfileStore.row(id, profile)) || profiles.put(id, profile) != null) throw invalid();
            }
            checkProfiles(bindings, profiles, true);
            return Map.copyOf(profiles);
        } catch (IllegalArgumentException malformed) {
            throw invalid();
        }
    }

    /** Reserve defaults even while renamed. Count the exact escaped bytes including both cached skins. */
    static void checkProfiles(List<Binding> bindings, Map<BotId, Profile> profiles) {
        checkProfiles(bindings, profiles, false);
    }

    private static void checkProfiles(List<Binding> bindings, Map<BotId, Profile> profiles, boolean loading) {
        var names = new HashSet<String>();
        var rows = new JsonArray();
        if (profiles.size() != bindings.size()) throw new IllegalArgumentException("Unexpected profile");
        for (var b : bindings) {
            var p = profiles.get(b.id());
            if (p == null) throw new IllegalArgumentException("Missing profile");
            String standard = BotRegistry.key(b.defaultName());
            if (!names.add(BotRegistry.key(b.name())) || !names.add(standard))
                throw new IllegalArgumentException("Name conflict");
            if (p.alias() != null) {
                String alias = BotRegistry.key(p.alias());
                // C1 allowed its lone, unskinned companion to adopt its own registered name.
                // Keep that name reserved for routing and every write, including an append.
                boolean legacy = loading && bindings.size() == 1 && p.skin() == null && p.texture() == null
                        && alias.equals(BotRegistry.key(b.name()));
                if (!legacy && !standard.equals(alias) && !names.add(alias))
                    throw new IllegalArgumentException("Alias conflict");
            }
            var t = p.texture();
            if (p.skin() != null && !SkinCatalog.valid(p.skin())) throw new IllegalArgumentException("Invalid skin");
            if (t != null && (t.source() == null || t.source().equals(new UUID(0, 0))
                    || !validText(t.value(), 8192) || !validText(t.signature(), 2048)))
                throw new IllegalArgumentException("Invalid local appearance");
            rows.add(ProfileStore.row(b.id(), p));
        }
        if (ProfileStore.document(rows).toString().getBytes(StandardCharsets.UTF_8).length > MAX_DOCUMENT_BYTES)
            throw new IllegalArgumentException("Local profiles too large");
    }

    private static boolean validText(String value, int limit) {
        return value != null && !value.isBlank() && value.length() <= limit
                && value.codePoints().noneMatch(c -> Character.getType(c) == Character.SURROGATE);
    }

    // Losing the whole minebot directory must not allow a second body beside an orphaned v8 save.
    private static void checkPlayerDirectories(Path world, List<Binding> known) throws IOException {
        String stats = WorldApi.directory(LevelResource.PLAYER_STATS_DIR);
        for (String directory : new LinkedHashSet<>(List.of(WorldApi.directory(LevelResource.PLAYER_OLD_DATA_DIR),
                WorldApi.directory(LevelResource.PLAYER_DATA_DIR), stats,
                WorldApi.directory(LevelResource.PLAYER_ADVANCEMENTS_DIR), "playerdata"))) {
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
                        if (known.stream().noneMatch(b -> id.equals(b.body())) || !Files.isRegularFile(path, NOFOLLOW_LINKS))
                            throw invalid();
                    } else if (directory.equals(stats)
                            && known.stream().anyMatch(b -> name.equalsIgnoreCase(b.name() + ".json"))
                            && !Files.isRegularFile(path, NOFOLLOW_LINKS)) throw invalid();
                }
            }
        }
    }

    private static IOException invalid() {
        return new IOException("Local companion unavailable. Check the name, owner and matching world backup.");
    }
}
