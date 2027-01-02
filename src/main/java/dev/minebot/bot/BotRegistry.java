package dev.minebot.bot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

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

        /** Only explicit display aliases may share the verified owner's account name. */
        default Verdict checkAlias(Binding binding, String alias) { return check(binding, alias); }
    }

    private final ProfileStore profiles;
    private final IdentityGuard guard;
    private final Map<UUID, List<Binding>> owners = new HashMap<>();
    private final Map<BotId, Binding> bindings = new LinkedHashMap<>();
    private final Map<String, Integer> reservedNames = new HashMap<>();
    private final Set<UUID> reservedBodies = new HashSet<>();
    private final Map<String, BotId> defaults = new HashMap<>();
    private final Set<UUID> blocked = new HashSet<>();
    private final Set<BotId> quarantined = new HashSet<>();
    private final Set<UUID> staticOwners = new HashSet<>();
    private final Map<UUID, Binding> reservations = new HashMap<>();
    private final Set<BotId> cancelled = new HashSet<>();
    private final Map<UUID, Integer> pendingLimits = new HashMap<>();
    private UUID host;
    private DedicatedRegistration dedicated;
    private OwnerLimits limits;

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
            var local = LocalRegistration.load(botsJson, world, profiles, guard, table.quarantined);
            table.host = local.host();
            table.limits = local.limits();
            for (var binding : table.limits.registrations()) table.register(binding);
            return table;
        }
        table.dedicated = new DedicatedRegistration(profiles.world(), world, botsJson);
        table.loadDedicated(world);
        return table;
    }

    /** Count old bindings even if a disabled profile, removal, or reassignment prevents routing. */
    private void loadDedicated(String world) throws IOException {
        var previous = dedicated.load();
        var claims = new HashMap<UUID, Integer>();
        var knownOwners = new HashSet<UUID>();
        var counts = new HashMap<UUID, Integer>();
        var candidates = new ArrayList<Binding>();
        for (JsonElement element : dedicated.rows()) {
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
                reservedBodies.add(body);
            }
            if (owner != null) {
                knownOwners.add(owner);
                counts.merge(owner, 1, Integer::sum);
            }
            if (name != null) reservedNames.merge(key(name), 1, Integer::sum);
            Camp camp = readCamp(row.get("camp"));
            if (id == null || body == null || owner == null || name == null || camp == null
                    || !name.matches("[A-Za-z0-9_-]{1,16}") || key(name).equals("all")) {
                if (owner != null) blocked.add(owner);
                continue;
            }
            candidates.add(new Binding(new BotId(id), owner, body, name, camp));
        }
        var priorIds = new HashMap<UUID, Binding>();
        var priorNames = new HashSet<String>();
        for (Binding b : previous.registrations()) {
            priorIds.put(b.id().value(), b);
            priorIds.put(b.body(), b);
            priorNames.add(key(b.name()));
            priorNames.add(key(b.defaultName()));
            knownOwners.add(b.owner());
            if (!atOwner(b)) staticOwners.add(b.owner());
        }
        var byId = new HashMap<BotId, Binding>();
        var added = new ArrayList<Binding>();
        for (Binding b : candidates) {
            var prior = priorIds.get(b.id().value());
            // A legacy receipt can establish whose slot would be displaced by a bad claim.
            // Defer both rosters until the operator repairs the row in its original position.
            if (prior == null) {
                var original = new BodySave(profiles.world(), b).previousOwner();
                if (original.isPresent() && !original.get().equals(b.owner())) {
                    blocked.add(original.get());
                    blocked.add(b.owner());
                    continue;
                }
            }
            if (claims.get(b.id().value()) != 1 || claims.get(b.body()) != 1
                    || knownOwners.contains(b.body()) || knownOwners.contains(b.id().value())
                    || priorIds.containsKey(b.owner()) || reservedNames.get(key(b.name())) != 1
                    || (prior != null ? !sameStaticIdentity(prior, b)
                        : priorIds.containsKey(b.body()) || priorNames.contains(key(b.name())))) {
                blocked.add(b.owner());
                continue;
            }
            byId.put(b.id(), b);
            if (prior == null) added.add(b);
        }
        // Quarantine a whole overfull import, never keep an arbitrary prefix.
        var overflow = new HashSet<UUID>();
        for (var entry : counts.entrySet()) {
            if (entry.getValue() > OwnerLimits.MAX) overflow.add(entry.getKey());
        }
        var newCounts = new HashMap<UUID, Integer>();
        for (var b : added) {
            if (newCounts.merge(b.owner(), 1, Integer::sum) + previous.roster(b.owner()).size() > OwnerLimits.MAX)
                overflow.add(b.owner());
        }
        blocked.addAll(overflow);
        var all = new ArrayList<>(previous.registrations());
        for (var b : added) {
            if (!overflow.contains(b.owner())) {
                all.add(b);
                staticOwners.add(b.owner());
            }
        }
        // Check guard evidence (including any previous logout receipt) before pinning an owner.
        for (var b : all) {
            boolean clash = atOwner(b) && (claims.containsKey(b.id().value()) || claims.containsKey(b.body())
                    || knownOwners.contains(b.id().value()) || knownOwners.contains(b.body())
                    || reservedNames.containsKey(key(b.name())) || reservedNames.containsKey(key(b.defaultName())));
            reserve(b);
            var active = atOwner(b) ? b : byId.get(b.id());
            if (clash || active == null || overflow.contains(b.owner()) || verifiedName(active) == null) {
                blocked.add(b.owner());
                continue;
            }
            register(active);
        }
        // A missing earlier claim makes every new ordinal for this owner ambiguous. Preserve the
        // pinned prefix and defer the entire extension until repair. Verified profiles remain
        // readable for diagnosis, but an unpinned identity is frozen and cannot enter recovery.
        all.removeIf(b -> blocked.contains(b.owner()) && !priorIds.containsKey(b.id().value()));
        limits = new OwnerLimits(all, previous.overrides());
        if (all.size() != previous.registrations().size()) dedicated.commit(limits, () -> true);
    }

    private static boolean sameStaticIdentity(Binding before, Binding after) {
        return !atOwner(before) && before.id().equals(after.id()) && before.owner().equals(after.owner())
                && before.body().equals(after.body()) && before.name().equals(after.name());
    }

    static Camp readCamp(JsonElement value) {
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

    public static String key(String name) {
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

    private boolean available(Binding binding, String name, boolean explicitAlias) {
        String normalized = key(name);
        if (reservedNames.containsKey(normalized) && (atOwner(binding) || !key(binding.name()).equals(normalized)))
            return false;
        if (defaults.containsKey(normalized) && !binding.id().equals(defaults.get(normalized))) return false;
        for (var pending : reservations.values()) {
            if (!binding.id().equals(pending.id()) && (normalized.equals(key(pending.name()))
                    || normalized.equals(key(pending.defaultName())))) return false;
        }
        return profiles.aliasAvailable(binding.id(), name) && (explicitAlias
                ? guard.checkAlias(binding, name) : guard.check(binding, name)) == Verdict.VERIFIED;
    }

    private String verifiedName(Binding b) {
        if (quarantined.contains(b.id()) || profiles.disabled(b.id())) return null;
        String display = profiles.get(b.id()).alias();
        String name = display == null ? defaultName(b) : display;
        return available(b, name, display != null) ? name : null;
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
            if (id == null) {
                // Only the actual local owner may learn why an already registered name is unavailable.
                if (owner.equals(host)) {
                    for (var entry : localRoster(owner).entrySet()) {
                        if (!key(entry.getValue()).equals(key(part))) continue;
                        if (quarantined.contains(entry.getKey()))
                            throw new IllegalArgumentException("Registered companion unavailable. Cannot verify saved data. "
                                    + "Preserve the player save and check the matching world backup.");
                        throw new IllegalArgumentException("Registered companion unavailable due to an identity conflict. "
                                + "Check for another player using this name.");
                    }
                }
                throw unavailable();
            }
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
        return reservedNames.containsKey(key(name)) || defaults.containsKey(key(name));
    }

    public synchronized boolean reserves(UUID body) {
        return reservedBodies.contains(body);
    }

    public synchronized void save(UUID owner, BotId id, String alias, String skin) {
        save(binding(owner, id), alias, skin);
    }

    private CompletionStage<Void> save(Binding b, String alias, String skin) {
        String current = alias == null ? defaultName(b) : alias(alias);
        if (!available(b, current, alias != null)) throw unavailable();
        return profiles.saveAsync(b.id(), alias, skin);
    }

    public String displayName(UUID owner, BotId id) {
        return currentName(owner, id).orElseThrow(BotRegistry::unavailable);
    }

    /** An integrated host can disconnect while an owner-only notification is being prepared. */
    synchronized Optional<String> currentName(UUID owner, BotId id) {
        Binding b = bindings.get(id);
        return b == null || !b.owner().equals(owner) ? Optional.empty() : Optional.ofNullable(verifiedName(b));
    }

    /** Only an admitted body's exact binding may retain a display name after routing shuts down. */
    synchronized String bodyName(Binding binding) {
        if (bindings.get(binding.id()) != binding) throw unavailable();
        if (profiles.writeFailed()) return profiles.retiringName(binding);
        return displayName(binding.owner(), binding.id());
    }

    public static boolean local(Binding binding) {
        return LocalRegistration.CAMP.equals(binding.camp());
    }

    public static boolean atOwner(Binding binding) {
        return local(binding) || DedicatedRegistration.CREATOR.equals(binding.camp());
    }

    public static String defaultName(Binding binding) {
        return binding.defaultName();
    }

    private void reserve(Binding b) {
        reservedNames.putIfAbsent(key(b.name()), 1);
        if (atOwner(b)) defaults.put(key(b.defaultName()), b.id());
        reservedBodies.add(b.body());
    }

    private void register(Binding b) {
        reserve(b);
        owners.computeIfAbsent(b.owner(), ignored -> new ArrayList<>()).add(b);
        bindings.put(b.id(), b);
    }

    /** Immutable slot order includes frozen and quarantined identities. Lookup still requires binding(). */
    public synchronized List<BotId> roster(UUID owner) { return limits.roster(owner); }

    /** Pinned recovery candidates. Local receipt faults must reach the scan for individual diagnostics. */
    public synchronized List<Binding> registrations() {
        return bindings.values().stream().filter(b -> limits.position(b.id()) < OwnerLimits.MAX).toList();
    }

    public synchronized int limit(UUID owner) {
        OwnerLimits.validateOwner(owner);
        return limits.limit(owner);
    }

    public synchronized boolean knownOwner(UUID owner) {
        return owner != null && (owner.equals(host) || !roster(owner).isEmpty()
                || limits.overrides().containsKey(owner) || canCreate(owner));
    }

    public synchronized boolean frozen(UUID owner, BotId id) {
        Binding binding = bindings.get(id);
        return binding == null || !binding.owner().equals(owner) || quarantined.contains(id) || profiles.disabled(id)
                || limits.position(id) >= Math.min(limit(owner), pendingLimits.getOrDefault(owner, OwnerLimits.MAX));
    }

    public synchronized boolean canCreate(UUID owner) {
        return owner != null && !blocked.contains(owner) && profiles.writable()
                && (host != null ? host.equals(owner) && !renameOnly(owner)
                                 : dedicated.creator(owner, staticOwners.contains(owner)));
    }

    public synchronized boolean limitAdministrator(UUID owner) {
        return owner != null && (host != null ? host.equals(owner) : dedicated.administrator(owner));
    }

    /** Caller authenticates the administrator. A pending decrease immediately closes admission. */
    public synchronized CompletionStage<Void> setLimit(UUID owner, int value) {
        OwnerLimits.validate(value);
        return changeLimit(owner, value);
    }

    public synchronized CompletionStage<Void> resetLimit(UUID owner) {
        return changeLimit(owner, null);
    }

    private CompletionStage<Void> changeLimit(UUID owner, Integer value) {
        OwnerLimits.validateOwner(owner);
        if (host != null && !host.equals(owner) || pendingLimits.containsKey(owner) || !profiles.writable())
            throw unavailable();
        pendingLimits.put(owner, value == null ? 1 : value);
        cancelCreation(owner);
        try {
            return profiles.membership(false, () -> {
                OwnerLimits next;
                synchronized (this) { next = limits.change(owner, value); }
                persist(next, profiles::writable);
                synchronized (this) { limits = next; }
            }).whenComplete((ok, error) -> {
                synchronized (this) { pendingLimits.remove(owner); }
            });
        } catch (RuntimeException ex) {
            pendingLimits.remove(owner);
            throw ex;
        }
    }

    private void persist(OwnerLimits next, BooleanSupplier authorized) throws IOException {
        if (host != null) profiles.commitLocal(next, authorized);
        else dedicated.commit(next, authorized);
    }

    public synchronized void cancelCreation(UUID owner) {
        var pending = reservations.get(owner);
        if (pending != null) cancelled.add(pending.id());
    }

    /** Only the authenticated owner can request creation. Admission is a separate server-thread step. */
    public synchronized CompletionStage<BotId> create(UUID owner, String name) {
        if (!canCreate(owner) || name == null || pendingLimits.containsKey(owner) || reservations.containsKey(owner)
                || roster(owner).size() >= limit(owner)) throw unavailable();
        String display = alias(name);
        var next = host == null ? DedicatedRegistration.create(owner, display) : LocalRegistration.create(owner, display);
        if (key(display).equals(key(next.name())) || !available(next, display, false) || !available(next, next.name(), false)
                || reservedBodies.contains(next.body())) throw unavailable();
        reservations.put(owner, next);
        try {
            return profiles.membership(host != null, () -> append(next))
                    .whenComplete((ok, error) -> {
                        synchronized (this) { release(next); }
                    }).thenApply(ok -> next.id());
        } catch (RuntimeException ex) {
            release(next);
            throw ex;
        }
    }

    private void release(Binding next) {
        reservations.remove(next.owner(), next);
        cancelled.remove(next.id());
    }

    private synchronized boolean authorized(Binding next) {
        UUID owner = next.owner();
        return !cancelled.contains(next.id()) && reservations.get(owner) == next
                && !pendingLimits.containsKey(owner) && roster(owner).size() < limit(owner)
                && canCreate(owner) && profiles.aliasAvailable(next.id(), next.defaultName());
    }

    /** All mutations are serialized by the profile writer. Never hold the registry monitor over disk IO. */
    private void append(Binding next) throws IOException {
        OwnerLimits updated;
        synchronized (this) {
            if (!authorized(next)) throw unavailable();
            updated = limits.append(next);
        }
        if (host == null && !BodyIdentity.unused(profiles.world(), next)) throw unavailable();
        persist(updated, () -> authorized(next));
        synchronized (this) {
            limits = updated;
            register(next);
        }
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
        if (b == null || !local(b) || !b.owner().equals(owner) || quarantined.contains(id)
                || guard.check(b, b.name()) != Verdict.VERIFIED) throw unavailable();
        return save(b, alias, profiles.forEdit(id).skin());
    }

    /** Legacy panel shortcut, subject to the same permission and slot checks. */
    public synchronized CompletionStage<BotId> addLocal(UUID owner) {
        var owned = owners.getOrDefault(owner, List.of());
        if (owned.size() != 1 || !local(owned.getFirst())) throw unavailable();
        return create(owner, "Nova");
    }

    /** A null nickname restores the default command name. Each edit preserves the other appearance field. */
    public synchronized void rename(UUID owner, BotId id, String alias) {
        renameAsync(owner, id, alias);
    }

    public synchronized CompletionStage<Void> renameAsync(UUID owner, BotId id, String alias) {
        Binding b = binding(owner, id);
        return save(b, alias, profiles.forEdit(id).skin());
    }

    public synchronized void setSkin(UUID owner, BotId id, String skin) {
        Binding b = binding(owner, id);
        save(b, profiles.forEdit(id).alias(), skin);
    }

    private static IllegalArgumentException unavailable() {
        return new IllegalArgumentException("Unknown or unavailable companion");
    }
}
