package dev.minebot.bot;

import com.google.gson.JsonElement;
import dev.minebot.bot.BotRegistry.Binding;
import java.io.IOException;
import java.util.*;

/** One immutable, committed world roster. Quarantine affects routing, never slot accounting. */
final class OwnerLimits {
    static final int MAX = 255;
    private final List<Binding> registrations;
    private final Map<UUID, Integer> overrides;
    private final Map<UUID, List<BotId>> rosters = new HashMap<>();
    private final Map<BotId, Integer> positions = new HashMap<>();

    OwnerLimits(List<Binding> registrations, Map<UUID, Integer> overrides) {
        this.registrations = List.copyOf(registrations);
        this.overrides = Map.copyOf(overrides);
        overrides.forEach((owner, limit) -> {
            validateOwner(owner);
            validate(limit);
        });
        var claimed = new HashSet<UUID>();
        for (Binding b : registrations) {
            validateOwner(b.owner());
            if (!claimed.add(b.id().value()) || !claimed.add(b.body()))
                throw new IllegalArgumentException("Duplicate companion identity");
            var ids = rosters.computeIfAbsent(b.owner(), ignored -> new ArrayList<>());
            if (ids.size() >= MAX) throw new IllegalArgumentException("Too many companions");
            positions.put(b.id(), ids.size());
            ids.add(b.id());
        }
        if (!Collections.disjoint(rosters.keySet(), claimed))
            throw new IllegalArgumentException("Player identity conflict");
        rosters.replaceAll((owner, ids) -> List.copyOf(ids));
    }

    static void validateOwner(UUID owner) {
        if (owner == null || owner.equals(new UUID(0, 0))) throw new IllegalArgumentException("Invalid owner");
    }

    static void validate(int value) {
        if (value < 0 || value > MAX) throw new IllegalArgumentException("Limit must be between 0 and 255");
    }

    static int integer(JsonElement value) throws IOException {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                || !value.getAsString().matches("0|[1-9][0-9]{0,2}") || value.getAsInt() > MAX)
            throw new IOException("Invalid roster value");
        return value.getAsInt();
    }

    List<Binding> registrations() { return registrations; }
    Map<UUID, Integer> overrides() { return overrides; }
    int limit(UUID owner) { return overrides.getOrDefault(owner, 1); }
    List<BotId> roster(UUID owner) { return rosters.getOrDefault(owner, List.of()); }
    int position(BotId id) { return positions.getOrDefault(id, MAX); }

    OwnerLimits change(UUID owner, Integer value) {
        var next = new HashMap<>(overrides);
        if (value == null) next.remove(owner);
        else next.put(owner, value);
        return new OwnerLimits(registrations, next);
    }

    OwnerLimits append(Binding binding) {
        if (roster(binding.owner()).size() >= limit(binding.owner()))
            throw new IllegalArgumentException("No free companion slot");
        var next = new ArrayList<>(registrations);
        next.add(binding);
        return new OwnerLimits(next, overrides);
    }
}
