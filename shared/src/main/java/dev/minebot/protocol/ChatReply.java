package dev.minebot.protocol;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Both callers check HTTP status before passing a 200 body here. Content remains untrusted. */
public final class ChatReply {
    public static final int MAX_BYTES = 64 * 1024;

    private ChatReply() {}

    public static String content(byte[] body) throws IOException {
        if (body == null || body.length > MAX_BYTES) throw new IOException();
        var text = UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
        var doc = StrictJson.readObject(new StringReader(text));
        if (doc.has("error") && !doc.get("error").isJsonNull()) throw new IOException();
        if (!(doc.get("choices") instanceof JsonArray choices) || choices.isEmpty()
                || !(choices.get(0) instanceof JsonObject first)) throw new IOException();
        if (first.has("finish_reason") && !new JsonPrimitive("stop").equals(first.get("finish_reason")))
            throw new IOException();
        if (!(first.get("message") instanceof JsonObject message)
                || !(message.get("content") instanceof JsonPrimitive value)
                || !value.isString() || value.getAsString().isBlank()) throw new IOException();
        return value.getAsString();
    }
}
