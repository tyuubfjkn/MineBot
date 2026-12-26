package dev.minebot.protocol;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.CharBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Same on-disk contract for startup and rotation. Do not expose or stringify the stored key. */
public final class ProviderPair {
    private final URI endpoint;
    private final String key;
    public final String model;
    public final boolean verified;

    private ProviderPair(URI endpoint, String key, String model, boolean verified) {
        this.endpoint = endpoint;
        this.key = key;
        this.model = model;
        this.verified = verified;
    }

    public static ProviderPair load(Path directory) throws IOException {
        var file = directory.resolve("provider.json");
        var secret = directory.resolve("api-key");
        if (!directory.isAbsolute() || !Files.isDirectory(directory, NOFOLLOW_LINKS)
                || !Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > 16384
                || !Files.isRegularFile(secret, NOFOLLOW_LINKS) || Files.size(secret) > 4134)
            throw new IOException();
        var json = StrictJson.readObject(Files.newBufferedReader(file));
        if (!json.keySet().equals(Set.of("id", "endpoint", "model", "verified"))
                || !(json.get("verified") instanceof JsonPrimitive verified) || !verified.isBoolean())
            throw new IOException();
        var raw = text(json, "id");
        UUID id = UUID.fromString(raw);
        if (!id.toString().equalsIgnoreCase(raw) || id.equals(new UUID(0, 0))) throw new IOException();
        var uri = URI.create(text(json, "endpoint"));
        var model = text(json, "model");
        validateTarget(uri, model);
        var fields = Files.readString(secret).split("\n", -1);
        if (fields.length != 3 || !fields[0].equals(id.toString()) || !fields[1].matches("[!-~]{1,4096}")
                || !fields[2].isEmpty()) throw new IOException();
        return new ProviderPair(uri, fields[1], model, verified.getAsBoolean());
    }

    private static String text(JsonObject json, String field) throws IOException {
        if (!(json.get(field) instanceof JsonPrimitive value) || !value.isString()) throw new IOException();
        return value.getAsString();
    }

    public static void validateTarget(URI uri, String model) {
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getPort() == 0
                || uri.getPort() > 65535 || !uri.toString().matches("[!-~]{1,2048}")
                || model == null || !model.matches("[A-Za-z0-9._:/-]{1,256}")) {
            throw new IllegalArgumentException();
        }
    }

    public void checkRotation(URI next, char[] replacement) {
        if (!endpoint.equals(next) && key.contentEquals(CharBuffer.wrap(replacement)))
            throw new IllegalArgumentException();
    }

    public HttpRequest.Builder request() {
        return HttpRequest.newBuilder(endpoint).header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json");
    }
}
