package dev.minebot.world;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.minebot.bot.ProfileStore;
import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.slf4j.LoggerFactory;

/** Immutable startup snapshot for one save. No level or player access on the loader thread. */
public final class WorkPolicy {
    private record Corner(int x, int y, int z) {}
    private record Region(String dimension, Corner low, Corner high) {
        boolean includes(String key, int x, int y, int z) {
            return dimension.equals(key) && x >= low.x && x <= high.x && y >= low.y && y <= high.y
                    && z >= low.z && z <= high.z;
        }
    }

    private static final WorkPolicy CLOSED = new WorkPolicy(List.of(), List.of());

    public static WorkPolicy closed() { return CLOSED; }

    private final List<Region> allow, deny;

    private WorkPolicy(List<Region> allow, List<Region> deny) {
        this.allow = List.copyOf(allow);
        this.deny = List.copyOf(deny);
    }

    public static WorkPolicy load(Path file, String world) {
        try {
            var document = ProfileStore.readObject(file);
            boolean allowed = false;
            for (var key : document.getAsJsonArray("allowedWorlds"))
                if (string(key).equals(world)) allowed = true;
            if (!allowed) return CLOSED;
            return new WorkPolicy(regions(document, "allowedRegions", world), regions(document, "deniedRegions", world));
        } catch (NoSuchFileException missing) {
            return CLOSED;
        } catch (IOException | RuntimeException invalid) {
            LoggerFactory.getLogger(WorkPolicy.class).warn("Work disabled. Check MineBot policy.json.");
            return CLOSED;
        }
    }

    private static List<Region> regions(JsonObject document, String key, String world) {
        var result = new ArrayList<Region>();
        var rows = document.getAsJsonArray(key);
        if (rows.size() > 1024) throw new IllegalArgumentException("Too many work regions");
        for (var row : rows) {
            var fields = row.getAsJsonObject();
            if (!fields.keySet().equals(Set.of("world", "dimension", "min", "max")))
                throw new IllegalArgumentException("Invalid region");
            var dimension = string(fields.get("dimension"));
            var low = corner(fields.get("min"));
            var high = corner(fields.get("max"));
            if (!dimension.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
                    || low.x > high.x || low.y > high.y || low.z > high.z)
                throw new IllegalArgumentException("Invalid region bounds");
            if (string(fields.get("world")).equals(world)) result.add(new Region(dimension, low, high));
        }
        return result;
    }

    private static String string(JsonElement value) {
        if (!value.getAsJsonPrimitive().isString() || value.getAsString().isBlank())
            throw new IllegalArgumentException("Invalid world or dimension");
        return value.getAsString();
    }

    private static Corner corner(JsonElement value) {
        var coords = value.getAsJsonArray();
        if (coords.size() != 3) throw new IllegalArgumentException("Expected three coordinates");
        for (var number : coords)
            if (!number.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException("Invalid coordinate");
        return new Corner(coords.get(0).getAsBigDecimal().intValueExact(),
                coords.get(1).getAsBigDecimal().intValueExact(), coords.get(2).getAsBigDecimal().intValueExact());
    }

    boolean contains(String dimension, int x, int y, int z) {
        for (var region : deny) if (region.includes(dimension, x, y, z)) return false;
        for (var region : allow) if (region.includes(dimension, x, y, z)) return true;
        return false;
    }
}
