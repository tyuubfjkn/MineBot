package dev.minebot.protocol;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.CharBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.GroupPrincipal;
import java.util.Map;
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

    /** Host-entered credentials. URI parsing errors can contain the entire input. */
    public static ProviderPair temporary(String endpoint, String model, String key) {
        if (endpoint == null || !validKey(key)) throw new IllegalArgumentException();
        URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException();
        }
        validateTarget(uri, model);
        // These values are shown in plain text on subsequent setup screens.
        if (model.contains(key) || endpoint.contains(key)) throw new IllegalArgumentException();
        return new ProviderPair(uri, key, model, false);
    }

    private static boolean validKey(String key) {
        return key != null && key.matches("[!-~]{1,4096}");
    }

    public URI endpoint() { return endpoint; }

    /** Game and administrator probes choose the dialect once, before any paid dispatch. */
    public static JsonObject chatBody(URI endpoint, String model, int tokens) {
        var body = new JsonObject();
        body.addProperty("model", model);
        boolean luna = model.matches("gpt-6-luna(?:-\\d{4}-\\d{2}-\\d{2})?");
        boolean modern = luna || "api.openai.com".equalsIgnoreCase(endpoint.getHost());
        body.addProperty(modern ? "max_completion_tokens" : "max_tokens", tokens);
        if (luna) body.addProperty("reasoning_effort", "none");
        return body;
    }

    /** Never redirect an existing credential. Even an explicit default port is a change. */
    public ProviderPair withModel(String target, String next) {
        if (!endpoint.toString().equals(target)) throw new IllegalArgumentException();
        return temporary(target, next, key);
    }

    public static ProviderPair load(Path directory) throws IOException {
        var file = directory.resolve("provider.json");
        var secret = directory.resolve("api-key");
        if (!directory.isAbsolute() || !Files.isDirectory(directory, NOFOLLOW_LINKS)
                || !Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > 16384
                || !Files.isRegularFile(secret, NOFOLLOW_LINKS) || Files.size(secret) > 4134)
            throw new IOException();
        if (directory.normalize().equals(directory.getFileSystem().getPath("/etc/minebot"))) {
            if (!directory.getFileSystem().supportedFileAttributeViews().contains("unix")
                    || !directory.equals(directory.toRealPath())) throw new IOException();
            for (var path : new Path[]{directory, file, secret})
                requireSystemMetadata(Files.readAttributes(path, "unix:uid,group,mode,nlink", NOFOLLOW_LINKS),
                        path.equals(directory));
        }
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
        if (fields.length != 3 || !fields[0].equals(id.toString()) || !validKey(fields[1])
                || !fields[2].isEmpty()) throw new IOException();
        return new ProviderPair(uri, fields[1], model, verified.getAsBoolean());
    }

    /** Match the wizard's root-owned system installation. Private rehearsals use a separate path. */
    static void requireSystemMetadata(Map<String, Object> attrs, boolean directory) throws IOException {
        if (!Integer.valueOf(0).equals(attrs.get("uid"))
                || !(attrs.get("group") instanceof GroupPrincipal group) || !group.getName().equals("minebot")
                || !(attrs.get("mode") instanceof Integer mode) || (mode & 07777) != (directory ? 0750 : 0640)
                || !directory && !Integer.valueOf(1).equals(attrs.get("nlink"))) throw new IOException();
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

    /** Check untrusted dialogue without exposing the stored credential to callers or diagnostics. */
    public boolean containsCredential(String text) {
        return text.contains(key);
    }

    public HttpRequest.Builder request() {
        return HttpRequest.newBuilder(endpoint).header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json");
    }
}
