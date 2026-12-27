package dev.minebot.bot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.CompletionStage;

/** One registration table for one save. Command callers supply authenticated owner UUIDs. */
public final class BotRegistry {
    public record Camp(String dimension, int x, int y, int z) {}
    public record Binding(BotId id, UUID owner, UUID body, String name, Camp camp, String defaultName) {
        public Binding(BotId id, UUID owner, UUID body, String name, Camp camp) {
            this(id, owner, body, name, camp,
                    LocalRegistration.CAMP.equals(camp) ? LocalRegistration.DEFAULT_NAME : name);
        }
    }
    public enum Verdict { VERIFIED, CONFLICT, UNKNOWN }

    /**
     * Consult an already prepared snapshot, including the registered name, current alias, UUID
     * and any vanilla body data. A missing lookup or unproven player file must yield UNKNOWN.
     * Implementations must neither block the game thread nor treat a display profile as provenance.
     */
    @FunctionalInterface
    public interface IdentityGuard {
        Verdict check(Binding binding, String currentName);
    }

    private final ProfileStore profiles;
    private final IdentityGuard guard;
    private final Map<UUID, List<Binding>> owners = new HashMap<>();
    private final Map<BotId, Binding> bindings = new HashMap<>();
    private final Map<String, Integer> reservedNames = new HashMap<>();
    private final Set<UUID> reservedBodies = new HashSet<>();

    private BotRegistry(ProfileStore profiles, IdentityGuard guard) {
        this.profiles = Objects.requireNonNull(profiles);
        this.guard = Objects.requireNonNull(guard);
    }

    /** Load on the startup/IO worker. The caller selects the world key associated with this save. */
    public static BotRegistry load(Path botsJson, String world, ProfileStore profiles, IdentityGuard guard)
            throws IOException {
        if (world == null || world.isBlank()) throw new IllegalArgumentException("Missing world key");
        var table = new BotRegistry(profiles, guard);
        if (botsJson.endsWith("minebot/" + LocalRegistration.FILE)) {
            for (var binding : LocalRegistration.load(botsJson, world, profiles)) {
                // The current alias may conflict with a guest. Only the authenticated local
                // rename path can repair it. A compromised internal identity blocks admission.
                if (guard.check(binding, binding.name()) != Verdict.VERIFIED)
                    throw new IOException("Local companion identity unavailable");
                table.registerLocal(binding);
            }
            return table;
        }
        var claims = new HashMap<UUID, Integer>();
        var knownOwners = new HashSet<UUID>();
        var candidates = new ArrayList<Binding>();
        for (JsonElement element : ProfileStore.readRows(botsJson, "bots")) {
            if (!element.isJsonObject()) continue;
            var row = element.getAsJsonObject();
            if (!world.equals(string(row, "world"))) continue;
            UUID id = parseUuid(string(row, "id"));
            UUID body = parseUuid(string(row, "body"));
            UUID owner = parseUuid(string(row, "owner"));
            String name = string(row, "name");
            // Even a partially malformed row keeps its identifiable claims reserved.
            if (id != null) claims.merge(id, 1, Integer::sum);
            if (body != null) {
                claims.merge(body, 1, Integer::sum);
                table.reservedBodies.add(body);
            }
            if (owner != null) knownOwners.add(owner);
            if (name != null) table.reservedNames.merge(key(name), 1, Integer::sum);
            if (id == null || body == null || owner == null || name == null
                    || !name.matches("[A-Za-z0-9_-]{1,16}") || key(name).equals("all")) continue;
            Camp camp = readCamp(row.get("camp"));
            if (camp != null) candidates.add(new Binding(new BotId(id), owner, body, name, camp));
        }
        for (Binding b : candidates) {
            if (claims.get(b.id().value()) != 1 || claims.get(b.body()) != 1
                    || knownOwners.contains(b.body()) || knownOwners.contains(b.id().value())
                    || table.reservedNames.get(key(b.name())) != 1 || table.verifiedName(b) == null) continue;
            table.owners.computeIfAbsent(b.owner(), ignored -> new ArrayList<>()).add(b);
            table.bindings.put(b.id(), b);
        }
        return table;
    }

    private static Camp readCamp(JsonElement value) {
        if (value == null || !value.isJsonObject()) return null;
        var camp = value.getAsJsonObject();
        String dimension = string(camp, "dimension");
        if (dimension == null || !dimension.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) return null;
        try {
            return new Camp(dimension, coordinate(camp, "x"), coordinate(camp, "y"), coordinate(camp, "z"));
        } catch (IllegalArgumentException | ArithmeticException ex) {
            return null;
        }
    }

    private static int coordinate(JsonObject camp, String axis) {
        var n = camp.get(axis);
        if (n == null || !n.isJsonPrimitive() || !n.getAsJsonPrimitive().isNumber())
            throw new IllegalArgumentException("Invalid camp coordinate");
        return n.getAsBigDecimal().intValueExact();
    }

    static UUID parseUuid(String raw) {
        if (raw == null) return null;
        try {
            UUID id = UUID.fromString(raw);
            return id.toString().equalsIgnoreCase(raw) && !id.equals(new UUID(0, 0)) ? id : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    static String string(JsonObject obj, String field) {
        JsonElement e = obj.get(field);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }

    static String key(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    static String alias(String name) {
        String normalized = Normalizer.normalize(name, Normalizer.Form.NFKC);
        if (normalized.isEmpty() || key(normalized).equals("all") || normalized.codePoints().anyMatch(c ->
                Character.isWhitespace(c) || Character.isSpaceChar(c) || Character.isISOControl(c)
                        || Character.getType(c) == Character.FORMAT || Character.getType(c) == Character.SURROGATE
                        || c == ',' || c == '{' || c == '}'))
            throw new IllegalArgumentException("Invalid companion alias");
        return normalized;
    }

    private boolean available(Binding binding, String name) {
        boolean reserved = reservedNames.containsKey(key(name)) && (local(binding) || !key(binding.name()).equals(key(name)));
        return !reserved && profiles.aliasAvailable(binding.id(), name) && guard.check(binding, name) == Verdict.VERIFIED;
    }

    private String verifiedName(Binding b) {
        if (profiles.disabled(b.id())) return null;
        String display = profiles.get(b.id()).alias();
        String name = display == null ? defaultName(b) : display;
        return available(b, name) ? name : null;
    }

    public synchronized List<BotId> resolve(UUID owner, String selector) {
        if (owner == null || selector == null) throw unavailable();
        var owned = owners.getOrDefault(owner, List.of());
        var names = new LinkedHashMap<String, BotId>();
        for (Binding b : owned) {
            String name = verifiedName(b);
            if (name != null) names.put(key(name), b.id());
        }
        if (key(selector).equals("all") && !names.isEmpty()) return List.copyOf(names.values());
        var result = new LinkedHashSet<BotId>();
        for (String part : selector.split(",", -1)) {
            BotId id = names.get(key(alias(part)));
            if (id == null) throw unavailable();
            result.add(id);
        }
        return List.copyOf(result);
    }

    /** Recheck this at the point of use, including after any asynchronous callback. */
    public synchronized Binding binding(UUID owner, BotId id) {
        Binding b = bindings.get(id);
        if (b == null || !b.owner().equals(owner) || verifiedName(b) == null) throw unavailable();
        return b;
    }

    /** Keep registered names reserved even if a damaged profile prevents command routing. */
    public synchronized boolean reserves(String name) {
        return reservedNames.containsKey(key(name));
    }

    public synchronized boolean reserves(UUID body) {
        return reservedBodies.contains(body);
    }

    public synchronized void save(UUID owner, BotId id, String alias, String skin) {
        save(binding(owner, id), alias, skin);
    }

    private CompletionStage<Void> save(Binding b, String alias, String skin) {
        String current = alias == null ? defaultName(b) : alias(alias);
        if (!available(b, current)) throw unavailable();
        return profiles.saveAsync(b.id(), alias, skin);
    }

    public synchronized String displayName(UUID owner, BotId id) {
        Binding b = binding(owner, id);
        String alias = profiles.get(id).alias();
        return alias == null ? defaultName(b) : alias;
    }

    public static boolean local(Binding binding) {
        return LocalRegistration.CAMP.equals(binding.camp());
    }

    public static String defaultName(Binding binding) {
        return binding.defaultName();
    }

    private void registerLocal(Binding b) {
        owners.computeIfAbsent(b.owner(), ignored -> new ArrayList<>()).add(b);
        bindings.put(b.id(), b);
        reservedNames.put(key(b.name()), 1);
        reservedBodies.add(b.body());
    }

    /** Host panel only. Includes an alias that can no longer route commands after a name collision. */
    public synchronized Map<BotId, String> localRoster(UUID owner) {
        var roster = new LinkedHashMap<BotId, String>();
        for (Binding b : owners.getOrDefault(owner, List.of())) {
            if (!local(b) || profiles.disabled(b.id())) continue;
            String alias = profiles.get(b.id()).alias();
            roster.put(b.id(), alias == null ? defaultName(b) : alias);
        }
        return Collections.unmodifiableMap(roster);
    }

    /** A C1 alias may match its own internal name. Keep the roster visible solely for repair. */
    public synchronized boolean renameOnly(UUID owner) {
        var owned = owners.getOrDefault(owner, List.of());
        if (owned.size() != 1 || !local(owned.getFirst())) return false;
        var binding = owned.getFirst();
        if (profiles.disabled(binding.id())) return false;
        String alias = profiles.get(binding.id()).alias();
        return alias != null && key(alias).equals(key(binding.name()));
    }

    /** Caller authenticates the local host and requires an offline target. */
    public synchronized CompletionStage<Void> renameLocal(UUID owner, BotId id, String alias) {
        Binding b = bindings.get(id);
        if (b == null || !local(b) || !b.owner().equals(owner)
                || guard.check(b, b.name()) != Verdict.VERIFIED) throw unavailable();
        return save(b, alias, profiles.get(id).skin());
    }

    /** Only the authenticated local host may request the second slot. No admission is implied. */
    public synchronized CompletionStage<BotId> addLocal(UUID owner) {
        var owned = owners.getOrDefault(owner, List.of());
        if (owned.size() != 1 || !local(owned.getFirst())) throw unavailable();
        Binding next = LocalRegistration.second(owner);
        if (!available(next, next.defaultName())) throw unavailable();
        return profiles.appendLocal(next).thenApply(ignored -> {
            synchronized (this) {
                // The writer never consults the live world. Routing rechecks the current guard.
                if (profiles.disabled(next.id())) throw unavailable();
                registerLocal(next);
                return next.id();
            }
        });
    }

    /** A null nickname restores the default command name. Each edit preserves the other appearance field. */
    public synchronized void rename(UUID owner, BotId id, String alias) {
        renameAsync(owner, id, alias);
    }

    public synchronized CompletionStage<Void> renameAsync(UUID owner, BotId id, String alias) {
        Binding b = binding(owner, id);
        return save(b, alias, profiles.get(id).skin());
    }

    public synchronized void setSkin(UUID owner, BotId id, String skin) {
        Binding b = binding(owner, id);
        save(b, profiles.get(id).alias(), skin);
    }

    private static IllegalArgumentException unavailable() {
        return new IllegalArgumentException("Unknown or unavailable companion");
    }
}
