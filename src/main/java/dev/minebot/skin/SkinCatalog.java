package dev.minebot.skin;

import com.google.gson.JsonObject;
import dev.minebot.bot.ProfileStore;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.slf4j.LoggerFactory;

/** Optional startup-only catalogue. An entry is {"name":"Copper","player":"ExampleCopper"}. */
public final class SkinCatalog {
    record Entry(String name, String player) {}
    private static final int MAX_BYTES = 16 * 1024;
    private final Map<String, Entry> entries = new LinkedHashMap<>();

    private SkinCatalog() {}

    public static SkinCatalog empty() { return new SkinCatalog(); }

    public static boolean valid(String name) {
        return name != null && name.length() <= 16 && name.matches("[A-Za-z0-9_]+");
    }

    public static SkinCatalog load(Path file) {
        var catalog = new SkinCatalog();
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw new IOException();
            var document = ProfileStore.readObject(new InputStreamReader(
                    new ByteArrayInputStream(bytes), StandardCharsets.UTF_8.newDecoder()));
            if (document.size() != 1 || !(document.get("skins") instanceof com.google.gson.JsonArray rows)
                    || rows.size() > 32) throw new IOException();
            for (var element : rows) {
                if (!(element instanceof JsonObject row) || row.size() != 2) throw new IOException();
                var entry = new Entry(read(row, "name"), read(row, "player"));
                if (catalog.entries.putIfAbsent(entry.name().toLowerCase(Locale.ROOT), entry) != null)
                    throw new IOException();
            }
            return catalog;
        } catch (NoSuchFileException absent) {
            return new SkinCatalog();
        } catch (IOException | RuntimeException invalid) {
            LoggerFactory.getLogger(SkinCatalog.class).warn("Custom skins disabled. Check skins.json.");
            return new SkinCatalog();
        }
    }

    private static String read(JsonObject row, String key) throws IOException {
        var value = row.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || !valid(value.getAsString())) throw new IOException();
        return value.getAsString();
    }

    Entry find(String name) {
        return valid(name) ? entries.get(name.toLowerCase(Locale.ROOT)) : null;
    }

    List<String> names() {
        return entries.values().stream().map(Entry::name).toList();
    }
}
