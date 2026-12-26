package dev.minebot.protocol;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.Reader;

public final class StrictJson {
    private StrictJson() {}

    /** Consumes and closes a strict JSON source, rejecting duplicate keys at any depth. */
    public static JsonObject readObject(Reader source) throws IOException {
        try (var reader = new JsonReader(source)) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement document = readValue(reader, 0);
            if (reader.peek() != JsonToken.END_DOCUMENT || !document.isJsonObject())
                throw new IOException("Expected a JSON object");
            return document.getAsJsonObject();
        } catch (JsonParseException | IllegalStateException | NumberFormatException ex) {
            throw new IOException("Invalid JSON document", ex);
        }
    }

    // Gson's general tree parser silently accepts duplicate object keys. Identity fields must be unambiguous.
    private static JsonElement readValue(JsonReader reader, int depth) throws IOException {
        if (depth > 64) throw new IOException("Excessive JSON nesting");
        return switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                reader.beginObject();
                var object = new JsonObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (object.has(name)) throw new IOException("Duplicate JSON member");
                    object.add(name, readValue(reader, depth + 1));
                }
                reader.endObject();
                yield object;
            }
            case BEGIN_ARRAY -> {
                reader.beginArray();
                var array = new JsonArray();
                while (reader.hasNext()) array.add(readValue(reader, depth + 1));
                reader.endArray();
                yield array;
            }
            case NUMBER -> new JsonPrimitive(new java.math.BigDecimal(reader.nextString()));
            case BOOLEAN -> new JsonPrimitive(reader.nextBoolean());
            case STRING -> new JsonPrimitive(reader.nextString());
            case NULL -> { reader.nextNull(); yield JsonNull.INSTANCE; }
            default -> throw new IOException("Expected a JSON value");
        };
    }
}
