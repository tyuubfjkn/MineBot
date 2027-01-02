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
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.function.BooleanSupplier;
import net.minecraft.SharedConstants;
import net.minecraft.world.level.storage.LevelResource;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/** All filesystem access is worker-only. The caller authenticates the host and serializes world opens. */
public final class LocalRegistration {
    static final String DEFAULT_NAME = "MineBot";
    private static final String SECOND_NAME = "Nova";
    static final String FILE = "local.json";
    private static final int PROFILE_BYTES = 64 * 1024;
    private static final int MAX_DOCUMENT_BYTES = PROFILE_BYTES * OwnerLimits.MAX;
    // Deliberately not a valid dimension identifier in an operator's bots.json.
    static final BotRegistry.Camp CAMP = new BotRegistry.Camp("@owner", 0, 0, 0);

    private LocalRegistration() {}

    /** Prepare control commands before the first join. This never allocates a companion. */
    public static Path prepare(Path world, UUID owner) throws IOException {
        return open(world, owner, null, true);
    }

    public static Path open(Path world, UUID owner, String selector) throws IOException {
        return open(world, owner, selector, false);
    }

    private static Path open(Path world, UUID owner, String selector, boolean prepare) throws IOException {
        world = world.toAbsolutePath().normalize();
        if (owner == null || owner.equals(new UUID(0, 0)) || !prepare && selector == null
                || world.getFileName() == null || !directory(world)) throw invalid();
        Path dir = world.resolve("minebot");
        Path file = dir.resolve(FILE);
        Path profiles = dir.resolve("profiles.json");
        if (Files.notExists(dir, NOFOLLOW_LINKS)) {
            if (!prepare && !DEFAULT_NAME.toLowerCase(Locale.ROOT).equals(selector.toLowerCase(Locale.ROOT))) throw invalid();
            checkPlayerDirectories(world, List.of(), false);
            var initial = new ArrayList<Binding>();
            var rows = new JsonArray();
            if (!prepare) {
                Binding first = binding(UUID.randomUUID(), owner, DEFAULT_NAME);
                if (!BodyIdentity.unused(world, first)) throw invalid();
                initial.add(first);
                rows.add(ProfileStore.row(first.id(), new Profile(null, null)));
            }
            // Exclusive directory creation is the claim. A partial write stays quarantined.
            Files.createDirectory(dir);
            Files.writeString(profiles, ProfileStore.document(rows).toString(), CREATE_NEW);
            Files.writeString(file, document(world, owner, new OwnerLimits(initial, Map.of()), false).toString(), CREATE_NEW);
        } else {
            var saved = inspect(world, false);
            if (!owner.equals(saved.registration.host)) throw invalid();
            boolean found = prepare;
            for (var b : saved.registration.limits.registrations()) {
                if (!owner.equals(b.owner())) throw invalid();
                String alias = saved.profiles().get(b.id()).alias();
                String name = alias == null ? b.defaultName() : alias;
                if (!prepare && BotRegistry.key(name).equals(BotRegistry.key(selector))) {
                    if (!new BodySave(world, b).available()) throw invalid();
                    found = true;
                }
            }
            if (!found && saved.registration.limits.roster(owner).isEmpty()
                    && saved.registration.limits.limit(owner) > 0
                    && DEFAULT_NAME.toLowerCase(Locale.ROOT).equals(selector.toLowerCase(Locale.ROOT))) {
                // The same writer lock and quota check apply after a settings-only first visit.
                try (var store = ProfileStore.open(world)) {
                    var registry = BotRegistry.load(file, world.getFileName().toString(), store, new BodyIdentity(world));
                    if (!registry.roster(owner).isEmpty()) throw invalid();
                    registry.create(owner, DEFAULT_NAME).toCompletableFuture().join();
                    found = true;
                } catch (RuntimeException unavailable) {
                    throw invalid();
                }
            }
            if (!found) throw invalid();
        }
        return file;
    }

    record Registration(UUID host, OwnerLimits limits, boolean legacy) {}
    private record Snapshot(Registration registration, Map<BotId, Profile> profiles) {}

    /** Revalidate the exact registration and its profiles under the world writer lock. */
    static Registration load(Path file, String key, ProfileStore profiles, BotRegistry.IdentityGuard guard,
                             Set<BotId> unavailable) throws IOException {
        file = file.toAbsolutePath().normalize();
        var world = file.getParent().getParent();
        if (!key.equals(world.getFileName().toString())) throw invalid();
        var saved = inspect(world, false);
        var registration = saved.registration;
        for (var binding : registration.limits.registrations()) {
            switch (guard.check(binding, binding.name())) {
                case VERIFIED -> {}
                case CONFLICT -> throw invalid();
                case UNKNOWN -> unavailable.add(binding.id());
            }
        }
        profiles.bindLocal(file, registration.host, registration.limits, saved.profiles());
        if (registration.legacy)
            ProfileStore.replace(file, document(world, registration.host, registration.limits, false));
        return registration;
    }

    private static Snapshot inspect(Path world, boolean live) throws IOException {
        Path dir = world.resolve("minebot");
        if (!directory(world) || !directory(dir)) throw invalid();
        var registration = readBindings(world, read(dir.resolve(FILE)));
        var bindings = registration.limits.registrations();
        var allowed = new HashSet<>(Set.of(FILE, "profiles.json", "profiles.lock"));
        for (var b : bindings) allowed.add(b.body() + ".state");
        synchronized (BodySave.StagedMarker.class) {
            try (var contents = Files.newDirectoryStream(dir)) {
                for (Path path : contents) {
                    var name = path.getFileName().toString();
                    if (live && !allowed.contains(name)) name = BodySave.StagedMarker.destination(path);
                    if (!allowed.contains(name) || !Files.isRegularFile(path, NOFOLLOW_LINKS)) throw invalid();
                }
            }
        }
        checkPlayerDirectories(world, bindings, live);
        return new Snapshot(registration, readProfiles(read(dir.resolve("profiles.json")), bindings));
    }

    /** A previous failed append or external repair must not be undone by a queued nickname or skin edit. */
    static void requireUnchanged(Path file, UUID host, OwnerLimits limits, JsonObject profiles) throws IOException {
        var dir = file.toAbsolutePath().normalize().getParent();
        var world = dir.getParent();
        if (!directory(world) || !directory(dir)
                || !read(file).equals(profiles)) throw invalid();
        var disk = readBindings(world, read(dir.resolve(FILE)));
        if (!matches(disk, host, limits)) throw invalid();
    }

    private static boolean matches(Registration disk, UUID host, OwnerLimits limits) {
        return !disk.legacy && disk.host.equals(host) && disk.limits.overrides().equals(limits.overrides())
                && disk.limits.registrations().equals(limits.registrations());
    }

    private static boolean directory(Path dir) throws IOException {
        return Files.isDirectory(dir, NOFOLLOW_LINKS) && dir.toRealPath().equals(dir.toRealPath(NOFOLLOW_LINKS));
    }

    private static JsonObject read(Path file) throws IOException {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > MAX_DOCUMENT_BYTES) throw invalid();
        return ProfileStore.readObject(file);
    }

    private static Registration readBindings(Path world, JsonObject doc) throws IOException {
        int schema = OwnerLimits.integer(doc.get("schema"));
        boolean legacy = schema == 1;
        if (!legacy && schema != 2 || !(doc.get("bots") instanceof JsonArray bots)
                || legacy && (bots.isEmpty() || bots.size() > 2) || bots.size() > OwnerLimits.MAX) throw invalid();
        UUID host = BotRegistry.parseUuid(BotRegistry.string(doc, "owner"));
        var bindings = new TreeMap<Integer, Binding>();
        var sorted = new TreeMap<Integer, JsonObject>();
        for (var element : bots) {
            if (!(element instanceof JsonObject row)) throw invalid();
            UUID id = BotRegistry.parseUuid(BotRegistry.string(row, "id"));
            UUID owner = BotRegistry.parseUuid(BotRegistry.string(row, "owner"));
            if (legacy && bindings.isEmpty()) host = owner;
            if (id == null || id.version() != 4 || id.variant() != 2 || owner == null || !owner.equals(host)) throw invalid();
            int index = legacy ? bindings.size() : OwnerLimits.integer(row.get("order"));
            String name = legacy ? (index == 0 ? DEFAULT_NAME : SECOND_NAME) : BotRegistry.string(row, "default");
            if (name == null || index >= bots.size() || sorted.put(index, row) != null) throw invalid();
            bindings.put(index, binding(id, owner, name));
        }
        if (host == null) throw invalid();
        var ordered = new JsonArray();
        sorted.values().forEach(ordered::add);
        doc.add("bots", ordered);
        OwnerLimits limits;
        try {
            for (var b : bindings.values()) {
                if (!b.defaultName().equals(BotRegistry.alias(b.defaultName()))) throw invalid();
            }
            limits = new OwnerLimits(List.copyOf(bindings.values()),
                    doc.has("limit") ? Map.of(host, OwnerLimits.integer(doc.get("limit"))) : Map.of());
        } catch (IllegalArgumentException ex) {
            throw invalid();
        }
        var expected = document(world, host, limits, legacy);
        // Gson's numeric equality can round fractional values to an integer.
        if (!expected.equals(doc)
                || !expected.get("schema").toString().equals(doc.get("schema").toString())
                || !expected.get("dataVersion").toString().equals(doc.get("dataVersion").toString())) throw invalid();
        return new Registration(host, limits, legacy);
    }

    static Binding binding(UUID id, UUID owner, String defaultName) throws IOException {
        UUID body = new UUID((id.getMostSignificantBits() & ~0xf000L) | 0x8000L, id.getLeastSignificantBits());
        String name = "MB-" + id.toString().replace("-", "").substring(0, 13);
        if (owner.equals(id) || owner.equals(body)) throw invalid();
        return new Binding(new BotId(id), owner, body, name, CAMP, defaultName);
    }

    static Binding create(UUID owner, String name) {
        try {
            return binding(UUID.randomUUID(), owner, name);
        } catch (IOException collision) {
            throw new IllegalArgumentException("Identity conflict", collision);
        }
    }

    /** Never inspect or claim existing bodies here. They may already be ACTIVE. */
    static void commit(Path world, UUID host, OwnerLimits before, OwnerLimits after,
                       JsonArray existing, BooleanSupplier current) throws IOException {
        var snapshot = inspect(world, true);
        if (!matches(snapshot.registration, host, before)
                || !snapshot.profiles.equals(readProfiles(ProfileStore.document(existing), before.registrations()))) throw invalid();
        var dir = world.resolve("minebot");
        var document = document(world, host, after, false);
        if (document.toString().getBytes(StandardCharsets.UTF_8).length > MAX_DOCUMENT_BYTES) throw invalid();
        JsonObject metadata = null;
        if (after.registrations().size() > before.registrations().size()) {
            var next = after.registrations().getLast();
            if (!BodyIdentity.unused(world, next)) throw invalid();
            var proposed = new HashMap<>(snapshot.profiles);
            proposed.put(next.id(), new Profile(null, null));
            checkProfiles(after.registrations(), proposed);
            var rows = existing.deepCopy();
            rows.add(ProfileStore.row(next.id(), proposed.get(next.id())));
            metadata = ProfileStore.document(rows);
        }
        if (!current.getAsBoolean()) throw invalid();
        // Registration commits last. A crash leaving a surplus profile quarantines further edits.
        if (metadata != null) ProfileStore.replace(dir.resolve("profiles.json"), metadata);
        ProfileStore.replace(dir.resolve(FILE), document);
    }

    private static JsonObject document(Path world, UUID host, OwnerLimits limits, boolean legacy) {
        var doc = new JsonObject();
        var version = SharedConstants.getCurrentVersion();
        doc.addProperty("schema", legacy ? 1 : 2);
        doc.addProperty("game", version.id());
        doc.addProperty("dataVersion", version.dataVersion().version());
        if (!legacy) {
            doc.addProperty("owner", host.toString());
            doc.addProperty("world", world.getFileName().toString());
            if (limits.overrides().containsKey(host)) doc.addProperty("limit", limits.limit(host));
        }
        var bots = new JsonArray();
        for (Binding b : limits.registrations()) {
            var row = new JsonObject();
            row.addProperty("world", world.getFileName().toString());
            row.addProperty("owner", b.owner().toString());
            row.addProperty("id", b.id().value().toString());
            row.addProperty("body", b.body().toString());
            row.addProperty("name", b.name());
            row.addProperty("camp", CAMP.dimension());
            if (!legacy) row.addProperty("order", limits.position(b.id()));
            if (!legacy || b.defaultName().equals(SECOND_NAME)) row.addProperty("default", b.defaultName());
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
        int budget = Math.max(PROFILE_BYTES, bindings.size() * (PROFILE_BYTES / 2));
        if (ProfileStore.document(rows).toString().getBytes(StandardCharsets.UTF_8).length > budget)
            throw new IllegalArgumentException("Local profiles too large");
    }

    private static boolean validText(String value, int limit) {
        return value != null && !value.isBlank() && value.length() <= limit
                && value.codePoints().noneMatch(c -> Character.getType(c) == Character.SURROGATE);
    }

    // Losing the whole minebot directory must not allow a second body beside an orphaned v8 save.
    private static void checkPlayerDirectories(Path world, List<Binding> known, boolean live) throws IOException {
        String stats = WorldApi.directory(LevelResource.PLAYER_STATS_DIR);
        for (String directory : new LinkedHashSet<>(List.of(WorldApi.directory(LevelResource.PLAYER_OLD_DATA_DIR),
                WorldApi.directory(LevelResource.PLAYER_DATA_DIR), stats,
                WorldApi.directory(LevelResource.PLAYER_ADVANCEMENTS_DIR), "playerdata"))) {
            Path dir = world.resolve(directory);
            if (Files.notExists(dir, NOFOLLOW_LINKS)) continue;
            if (!directory(dir)) throw invalid();
            try (var contents = Files.newDirectoryStream(dir)) {
                checkPlayerEntries(contents, directory, known, live);
            }
        }
    }

    static void checkPlayerEntries(Iterable<Path> contents, String directory, List<Binding> known,
                                   boolean live) throws IOException {
        String stats = WorldApi.directory(LevelResource.PLAYER_STATS_DIR);
        boolean saving = live && directory.equals(WorldApi.directory(LevelResource.PLAYER_DATA_DIR));
        var rotated = new HashSet<Path>();
        for (Path path : contents) {
            String name = path.getFileName().toString();
            int dot = name.indexOf('.');
            if (dot < 0) continue;
            UUID id = BotRegistry.parseUuid(name.substring(0, dot));
            // A logout receipt covers the current .dat only. Vanilla may also open the
            // backup, stats (including legacy name-based stats) and advancements.
            if (id != null && id.version() == 8) {
                if (known.stream().noneMatch(b -> id.equals(b.body()))) throw invalid();
                try {
                    requireRegular(path);
                } catch (NoSuchFileException vanished) {
                    // A live vanilla save unlinks the backup, then rotates the current file into it.
                    if (!saving || !(name.equals(id + ".dat") || name.equals(id + ".dat_old"))) throw vanished;
                    rotated.add(path.resolveSibling(id + ".dat"));
                }
            } else if (directory.equals(stats)
                    && known.stream().anyMatch(b -> name.equalsIgnoreCase(b.name() + ".json"))
                    && !Files.isRegularFile(path, NOFOLLOW_LINKS)) throw invalid();
        }
        for (Path data : rotated) checkRotation(data);
    }

    private static void requireRegular(Path path) throws IOException {
        if (!Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS).isRegularFile()) throw invalid();
    }

    private static void checkRotation(Path data) throws IOException {
        Path backup = data.resolveSibling(data.getFileName() + "_old");
        if (!directory(data.getParent())) throw invalid();
        // Worker only. Never accept a backup in place of the required current save.
        for (int attempt = 0; ; attempt++) {
            try {
                requireRegular(data);
                break;
            } catch (NoSuchFileException missing) {
                if (attempt == 3 || Thread.currentThread().isInterrupted()) throw missing;
                requireRegular(backup);
                java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
            }
        }
        try {
            requireRegular(backup);
        } catch (NoSuchFileException absent) {
            // The backup is optional while the current file is present.
        }
    }

    private static IOException invalid() {
        return new IOException("Local companion unavailable. Check the name, owner and matching world backup.");
    }
}
