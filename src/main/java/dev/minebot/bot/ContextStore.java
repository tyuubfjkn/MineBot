package dev.minebot.bot;

import com.google.gson.*;
import dev.minebot.model.WorldSummary.Exchange;
import dev.minebot.protocol.StrictJson;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/**
 * Optional, world-scoped context. The profile lock must outlive this store.
 * Startup reads and shutdown drains on IO workers. Game ticks only swap immutable values.
 */
public final class ContextStore implements AutoCloseable {
    public static final int DEFAULT_LIMIT = 65_536, MIN_LIMIT = 8_192;
    public static final int MAX_NOTES = 64, NOTE_CHARS = 320, NOTE_BYTES = 8192;
    private static final int MAX_SCOPES = 512, MAX_BYTES = 16 * 1024 * 1024;
    private static final Entry EMPTY = new Entry(DEFAULT_LIMIT, List.of());
    private static final Pattern ENDPOINT = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern TASK = Pattern.compile(
            "task: (?:mine_iron|bridge|follow|hold|return|return_to_owner|retreat|deliver|work)"
            + "(?: target=[1-8])? (?:started|running|paused|stopped|ended|finished|failed)");
    private static final Pattern RECEIPT = Pattern.compile(
            "verified: broken=[0-9]{1,6}, placed=[0-9]{1,6}, collected=[0-9]{1,6}, delivered=[0-9]{1,6}");
    // Persistent free text needs additional checks beyond the transient exchange filter.
    private static final Pattern IDENTITY = Pattern.compile("""
            (?iux)
            (?:玩家|用户|角色|游戏|主人|好友)\\s*(?:的?名|叫|是|[:=]|[a-z0-9_])
            | 姓名|名字|昵称|我叫|叫我|账[号户]|帐号|邮箱|电话|手机|微信|住址|口令|验证码
            | (?<![a-z0-9])(?:
                  (?:user|player|owner|screen|real|display|nick|account)[\\s_-]*(?:name|id)
                | name|uuid|xuid|uid|id|ign|qq|gamertag|account|e-?mail|phone|address|call\\s+me
                | secret|access[\\s_-]*key|passcode|passwd
              )(?![a-z0-9])
            | ^\\s*(?:player|user|owner)\\s+[a-z]
            | \\b(?:player|user|owner)(?:\\s*[:=]|\\s+(?:is\\b|(?-i:[A-Z])|[a-z]*[0-9_]))
            """);
    private static final Pattern LOCATION_OR_COMMAND = Pattern.compile("""
            (?iux)
            [@/\\\\\\p{Cf}\\p{Zl}\\p{Zp}] | [a-z0-9_-][.。][a-z]{2,}
            | (?:[a-f0-9]{0,4}:){2}
            | (?<![a-z])[xyz]\\s*(?:轴|[:=])?\\s*[-+−~^]?\\s*\\p{Nd}
            | \\p{Nd}++(?:[^\\p{L}\\p{Nd}]++\\p{Nd}++){2}
            """);

    public record Key(String endpoint, UUID owner, Set<BotId> targets) {
        public Key {
            targets = Set.copyOf(targets);
            if (!ENDPOINT.matcher(endpoint).matches() || owner == null || targets.isEmpty()
                    || targets.size() > 255 || targets.stream().anyMatch(id -> id.value() == null))
                throw new IllegalArgumentException("Invalid context scope.");
        }
    }

    public record Entry(int limit, List<String> notes) {
        public Entry {
            notes = List.copyOf(notes);
            if (limit < MIN_LIMIT || limit > DEFAULT_LIMIT || notes.size() > MAX_NOTES)
                throw new IllegalArgumentException("Invalid context size.");
            int bytes = 0;
            for (String note : notes) {
                if (!validNote(note) || (bytes += note.getBytes(StandardCharsets.UTF_8).length) > NOTE_BYTES)
                    throw new IllegalArgumentException("Invalid context note.");
            }
        }
    }

    public static boolean validNote(String note) {
        if (note == null || note.length() > NOTE_CHARS) return false;
        if (TASK.matcher(note).matches() || RECEIPT.matcher(note).matches()) return true;
        if (!note.startsWith("preference: ")) return false;
        String preference = note.substring("preference: ".length());
        try {
            if (Exchange.context(preference).equals("[redacted]")) return false;
            String normalized = Normalizer.normalize(preference, Normalizer.Form.NFKC);
            return !normalized.isBlank() && !IDENTITY.matcher(normalized).find()
                    && !LOCATION_OR_COMMAND.matcher(normalized).find();
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    @FunctionalInterface
    interface Writer { void replace(Path file, JsonObject document) throws IOException; }

    private final Path file;
    private final Writer writer;
    private final Map<Key, Entry> entries = new LinkedHashMap<>();
    private CompletableFuture<Void> drain = CompletableFuture.completedFuture(null);
    private boolean healthy = true, dirty, writing, closed;

    private ContextStore(Path file, Writer writer) {
        this.file = file;
        this.writer = Objects.requireNonNull(writer);
    }

    public static ContextStore memory() { return new ContextStore(null, ProfileStore::replace); }

    public static ContextStore open(Path world, boolean local) {
        return open(world, local, ProfileStore::replace);
    }

    static ContextStore open(Path world, boolean local, Writer writer) {
        var store = new ContextStore(world.resolve(local
                ? "minebot-context-local.json" : "minebot-context-dedicated.json"), writer);
        try {
            if (!Files.notExists(store.file, LinkOption.NOFOLLOW_LINKS)) store.load();
        } catch (IOException | RuntimeException invalid) {
            // Never rewrite a broken or foreign file with a partially decoded document.
            store.entries.clear();
            store.healthy = false;
        }
        return store;
    }

    public synchronized boolean healthy() { return healthy; }

    public synchronized Entry get(Key key) { return entries.getOrDefault(key, EMPTY); }

    public synchronized void put(Key key, Entry value) {
        if (closed) throw new IllegalStateException("Context store closed.");
        Objects.requireNonNull(key);
        if (Objects.requireNonNull(value).equals(get(key))) return;
        entries.remove(key);
        if (!value.equals(EMPTY)) entries.put(key, value);
        if (entries.size() > MAX_SCOPES) entries.remove(entries.keySet().iterator().next());
        changed();
    }

    /** Allow a private erasure even with the original provider switched off. */
    public synchronized void clear(UUID owner, Set<BotId> targets) {
        if (closed) throw new IllegalStateException("Context store closed.");
        if (entries.keySet().removeIf(k -> k.owner().equals(owner) && k.targets().equals(targets))) changed();
    }

    private void changed() {
        if (file == null || !healthy) return;
        dirty = true;
        if (writing) return;
        writing = true;
        drain = CompletableFuture.runAsync(this::saveChanges, job ->
                Thread.ofVirtual().name("minebot-context-writer").start(job));
    }

    private void saveChanges() {
        while (true) {
            Map<Key, Entry> snapshot;
            synchronized (this) {
                if (!dirty) {
                    writing = false;
                    return;
                }
                dirty = false;
                snapshot = new LinkedHashMap<>(entries);
            }
            try {
                var document = encode(snapshot);
                if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Invalid context destination");
                writer.replace(file, document);
            } catch (IOException | RuntimeException failure) {
                synchronized (this) {
                    healthy = false;
                    writing = false;
                }
                return;
            }
        }
    }

    @Override public void close() {
        CompletableFuture<Void> pending;
        synchronized (this) {
            closed = true;
            pending = drain;
        }
        pending.join();
    }

    private static JsonObject encode(Map<Key, Entry> snapshot) {
        var doc = new JsonObject();
        doc.addProperty("version", 1);
        var rows = new JsonArray();
        snapshot.forEach((key, value) -> {
            var row = new JsonObject();
            row.addProperty("endpoint", key.endpoint());
            row.addProperty("owner", key.owner().toString());
            var ids = new JsonArray();
            key.targets().stream().map(id -> id.value().toString()).sorted().forEach(ids::add);
            row.add("targets", ids);
            row.addProperty("limit", value.limit());
            var notes = new JsonArray();
            value.notes().forEach(notes::add);
            row.add("notes", notes);
            rows.add(row);
        });
        doc.add("scopes", rows);
        return doc;
    }

    private void load() throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
        byte[] bytes;
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = input.readNBytes(MAX_BYTES + 1);
        }
        if (bytes.length > MAX_BYTES) throw new IOException();
        var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
        var doc = StrictJson.readObject(new StringReader(text.toString()));
        if (doc.size() != 2 || integer(doc.get("version")) != 1) throw new IOException();
        var rows = doc.getAsJsonArray("scopes");
        if (rows.size() > MAX_SCOPES) throw new IOException();
        for (var element : rows) {
            var row = element.getAsJsonObject();
            if (row.size() != 5) throw new IOException();
            var targets = row.getAsJsonArray("targets");
            if (targets.size() > 255) throw new IOException();
            var ids = new HashSet<BotId>();
            for (var target : targets) if (!ids.add(new BotId(uuid(target)))) throw new IOException();
            var key = new Key(string(row.get("endpoint")), uuid(row.get("owner")), ids);
            var notes = row.getAsJsonArray("notes");
            if (notes.size() > MAX_NOTES) throw new IOException();
            var items = new ArrayList<String>();
            for (var note : notes) items.add(string(note));
            if (entries.putIfAbsent(key, new Entry(integer(row.get("limit")), items)) != null)
                throw new IOException();
        }
    }

    private static String string(JsonElement value) throws IOException {
        if (!value.getAsJsonPrimitive().isString()) throw new IOException();
        return value.getAsString();
    }

    private static UUID uuid(JsonElement value) throws IOException {
        String text = string(value);
        UUID id = UUID.fromString(text);
        if (!id.toString().equals(text)) throw new IOException();
        return id;
    }

    private static int integer(JsonElement value) throws IOException {
        if (!value.getAsJsonPrimitive().isNumber()) throw new IOException();
        return Integer.parseInt(value.getAsString());
    }
}
