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

    public static final class Empty extends IOException {}
    public static final class Truncated extends IOException {}

    public static String content(byte[] body) throws IOException {
        if (body == null || body.length > MAX_BYTES) throw new IOException();
        var text = UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
        if (text.isBlank()) throw new Empty();
        var doc = StrictJson.readObject(new StringReader(text));
        if (doc.has("error") && !doc.get("error").isJsonNull()) throw new IOException();
        if (!(doc.get("choices") instanceof JsonArray choices)) throw new IOException();
        if (choices.isEmpty()) throw new Empty();
        if (!(choices.get(0) instanceof JsonObject first)) throw new IOException();
        if (new JsonPrimitive("length").equals(first.get("finish_reason"))) throw new Truncated();
        if (first.has("finish_reason") && !new JsonPrimitive("stop").equals(first.get("finish_reason")))
            throw new IOException();
        if (!(first.get("message") instanceof JsonObject message)) throw new IOException();
        if (!message.has("content") || message.get("content").isJsonNull()) throw new Empty();
        if (!(message.get("content") instanceof JsonPrimitive value) || !value.isString()) throw new IOException();
        if (value.getAsString().isBlank()) throw new Empty();
        return value.getAsString();
    }
}
