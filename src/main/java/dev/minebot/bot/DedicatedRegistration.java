package dev.minebot.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.minebot.bot.BotRegistry.Binding;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** The operator's bots.json is read-only. Owner, body and registration order survive its removal or reordering. */
final class DedicatedRegistration {
    static final BotRegistry.Camp CREATOR = new BotRegistry.Camp("@creator", 0, 0, 0);
    private final Path file;
    private final String world;
    private final Path config;
    private final JsonObject configuration;
    private final Set<UUID> creators;
    private final Set<UUID> administrators;
    private JsonObject committed;

    DedicatedRegistration(Path root, String world, Path config) throws IOException {
        this.file = root.resolve("minebot/membership.json");
        this.world = world;
        this.config = config;
        configuration = ProfileStore.readObject(config);
        if (!(configuration.get("bots") instanceof JsonArray)) throw invalid();
        creators = configuration.has("creators") ? accounts("creators") : null;
        administrators = configuration.has("limitAdministrators") ? accounts("limitAdministrators") : Set.of();
    }

    JsonArray rows() { return configuration.getAsJsonArray("bots"); }
    boolean creator(UUID owner, boolean staticOwner) {
        return creators == null ? staticOwner : creators.contains(owner);
    }
    boolean administrator(UUID owner) { return administrators.contains(owner); }

    private Set<UUID> accounts(String key) throws IOException {
        if (!(configuration.get(key) instanceof JsonArray ids)) throw invalid();
        var values = new HashSet<UUID>();
        for (var item : ids) {
            if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) throw invalid();
            UUID id = BotRegistry.parseUuid(item.getAsString());
            if (id == null || !values.add(id)) throw invalid();
        }
        return Set.copyOf(values);
    }

    static Binding create(UUID owner, String name) {
        var generated = LocalRegistration.create(owner, name);
        return new Binding(generated.id(), owner, generated.body(), generated.name(), CREATOR, name);
    }

    private JsonObject read() throws IOException {
        if (Files.notExists(file, NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw invalid();
        return ProfileStore.readObject(file);
    }

    OwnerLimits load() throws IOException {
        committed = read();
        if (committed == null) return new OwnerLimits(List.of(), Map.of());
        if (OwnerLimits.integer(committed.get("schema")) != 1
                || !world.equals(BotRegistry.string(committed, "world"))
                || !(committed.get("limits") instanceof JsonObject limits)
                || !(committed.get("bots") instanceof JsonArray rows) || committed.size() != 4) throw invalid();
        var overrides = new HashMap<UUID, Integer>();
        for (var entry : limits.entrySet()) {
            UUID owner = BotRegistry.parseUuid(entry.getKey());
            if (owner == null || overrides.put(owner, OwnerLimits.integer(entry.getValue())) != null) throw invalid();
        }
        var ordered = new LinkedHashMap<UUID, TreeMap<Integer, Binding>>();
        var names = new HashSet<String>();
        try {
            for (var item : rows) {
                if (!(item instanceof JsonObject row)) throw invalid();
                UUID owner = BotRegistry.parseUuid(BotRegistry.string(row, "owner"));
                UUID id = BotRegistry.parseUuid(BotRegistry.string(row, "id"));
                UUID body = BotRegistry.parseUuid(BotRegistry.string(row, "body"));
                String name = BotRegistry.string(row, "name");
                String display = BotRegistry.string(row, "default");
                int order = OwnerLimits.integer(row.get("order"));
                if (owner == null || id == null || body == null || name == null || display == null
                        || !name.matches("[A-Za-z0-9_-]{1,16}") || !display.equals(BotRegistry.alias(display))
                        || !names.add(BotRegistry.key(name))) throw invalid();
                BotRegistry.Camp camp;
                if (row.has("camp")) {
                    camp = BotRegistry.readCamp(row.get("camp"));
                    if (camp == null || !name.equals(display)) throw invalid();
                } else {
                    camp = CREATOR;
                    if (id.version() != 4 || id.variant() != 2 || !names.add(BotRegistry.key(display))) throw invalid();
                }
                var b = new Binding(new BotId(id), owner, body, name, camp, display);
                if (camp == CREATOR && !b.equals(fromId(id, owner, display)) || !row.equals(row(b, order))) throw invalid();
                if (ordered.computeIfAbsent(owner, ignored -> new TreeMap<>()).put(order, b) != null) throw invalid();
            }
            var all = new ArrayList<Binding>();
            for (var list : ordered.values()) {
                if (list.lastKey() != list.size() - 1) throw invalid();
                all.addAll(list.values());
            }
            return new OwnerLimits(all, overrides);
        } catch (IllegalArgumentException ex) {
            throw invalid();
        }
    }

    private static Binding fromId(UUID id, UUID owner, String name) throws IOException {
        var b = LocalRegistration.binding(id, owner, name);
        return new Binding(b.id(), owner, b.body(), b.name(), CREATOR, name);
    }

    private static JsonObject row(Binding binding, int order) {
        var row = new JsonObject();
        row.addProperty("id", binding.id().value().toString());
        row.addProperty("owner", binding.owner().toString());
        row.addProperty("body", binding.body().toString());
        row.addProperty("name", binding.name());
        row.addProperty("default", binding.defaultName());
        row.addProperty("order", order);
        var location = binding.camp();
        if (!CREATOR.equals(location)) {
            var camp = new JsonObject();
            camp.addProperty("dimension", location.dimension());
            camp.addProperty("x", location.x());
            camp.addProperty("y", location.y());
            camp.addProperty("z", location.z());
            row.add("camp", camp);
        }
        return row;
    }

    /** IO worker only. Re-read permissions before authorizing a previously queued creation. */
    void commit(OwnerLimits limits, BooleanSupplier current) throws IOException {
        var doc = new JsonObject();
        doc.addProperty("schema", 1);
        doc.addProperty("world", world);
        var overrides = new JsonObject();
        limits.overrides().forEach((owner, limit) -> overrides.addProperty(owner.toString(), limit));
        doc.add("limits", overrides);
        var bots = new JsonArray();
        for (var b : limits.registrations()) bots.add(row(b, limits.position(b.id())));
        doc.add("bots", bots);
        // Gson's tree equality can round an edited decimal to the prior integer.
        if (!Objects.toString(committed).equals(Objects.toString(read()))
                || !configuration.toString().equals(ProfileStore.readObject(config).toString())
                || !current.getAsBoolean()) throw invalid();
        ProfileStore.replace(file, doc);
        committed = doc;
    }

    private static IOException invalid() { return new IOException("Invalid or changed companion membership"); }
}
