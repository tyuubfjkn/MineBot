package dev.minebot.admin;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import com.sun.security.auth.module.UnixSystem;
import dev.minebot.protocol.ChatReply;
import dev.minebot.protocol.ProviderPair;

import java.io.IOError;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpResponse.BodySubscribers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

public final class Setup {
    static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    private static final String FAILED = "Connection failed";

    public interface ConsoleIO {
        String readLine(String prompt);
        char[] readSecret();
        void print(String message);
    }

    public interface Probe {
        boolean check(URI endpoint, String model, char[] key) throws Exception;
    }

    public static void main(String[] args) {
        var console = System.console();
        if (console == null || !console.isTerminal() || !"Linux".equals(System.getProperty("os.name"))) {
            System.err.println("MineBot setup requires an interactive Linux terminal.");
            System.exit(2);
        }
        try {
            boolean root = new UnixSystem().getUid() == 0;
            Path directory;
            if (root && Arrays.equals(args, new String[]{"setup"})) {
                directory = SecretFiles.SYSTEM;
            } else if (!root && args.length == 3 && args[0].equals("setup") && args[1].equals("--directory")) {
                directory = Path.of(args[2]);
                if (!directory.isAbsolute() || !Files.isDirectory(directory)) throw new IOException();
            } else {
                throw new IOException();
            }
            System.exit(run(directory, new ConsoleIO() {
                public String readLine(String prompt) { return console.readLine("%s", prompt); }
                public char[] readSecret() { return console.readPassword("API key (hidden): "); }
                public void print(String message) { console.printf("%s%n", message); }
            }, Setup::probe));
        } catch (IOException | RuntimeException | IOError ignored) {
            System.err.println("Use sudo minebot setup or unprivileged minebot setup --directory PATH.");
            System.exit(2);
        }
    }

    public static int run(Path root, ConsoleIO io, Probe probe) {
        return run(root, io, probe, Files::deleteIfExists);
    }

    static int run(Path root, ConsoleIO io, Probe probe, SecretFiles.Cleanup cleanup) {
        char[] key = null;
        try {
            if (Files.notExists(root.resolve("provider.json")) && Files.notExists(root.resolve("api-key"))) {
                io.print("Not configured");
            }
            URI endpoint = URI.create(io.readLine("HTTPS endpoint: "));
            String model = io.readLine("Model: ");
            ProviderPair.validateTarget(endpoint, model);
            io.print("Target: " + endpoint);
            key = io.readSecret();
            SecretFiles.validateKey(key);
            String answer = io.readLine("Send one paid test request? [y/N] ");
            boolean test = "yes".equalsIgnoreCase(answer) || "y".equalsIgnoreCase(answer);
            if (!test && !"".equals(answer) && !"no".equalsIgnoreCase(answer) && !"n".equalsIgnoreCase(answer)) {
                io.print("Cancelled.");
                return 1;
            }
            try {
                SecretFiles.install(root, endpoint, model, key, test ? Objects.requireNonNull(probe) : null, cleanup);
            } catch (SecretFiles.CommittedWithWarning warning) {
                io.print(warning.getMessage());
            }
            io.print(test ? "Last request succeeded" : "Configured, unverified");
            return 0;
        } catch (ProbeFailure failure) {
            io.print(failure.status);
        } catch (IllegalArgumentException ignored) {
            io.print("Invalid HTTPS endpoint, model or key. Use a fresh key when changing endpoints.");
        } catch (IOException | RuntimeException | IOError ignored) {
            io.print("Setup failed. Check directory permissions, setup lock and configuration pair.");
        } finally {
            if (key != null) Arrays.fill(key, '\0');
        }
        return 1;
    }

    static final class ProbeFailure extends IOException {
        private final String status;

        private ProbeFailure(String status) { this.status = status; }
    }

    static void verify(Probe probe, URI endpoint, String model, char[] key) throws ProbeFailure {
        try {
            if (probe.check(endpoint, model, key)) return;
        } catch (ProbeFailure failure) {
            throw failure;
        } catch (Exception ignored) {
            // Do not emit provider messages, exception text, credentials or headers.
        }
        throw new ProbeFailure(FAILED);
    }

    static JsonObject probeBody(URI endpoint, String model) {
        var body = ProviderPair.chatBody(endpoint, model, 8);
        body.add("messages", JSON.toJsonTree(List.of(Map.of("role", "user", "content", "Reply OK."))));
        return body;
    }

    private static boolean probe(URI endpoint, String model, char[] key) throws Exception {
        var body = JSON.toJson(probeBody(endpoint, model));
        var request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer " + new String(key))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        var client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(5)).build();
        var future = client.<byte[]>sendAsync(request, info -> {
            if (info.statusCode() == 200) return BodyHandlers.limiting(BodyHandlers.ofByteArray(), ChatReply.MAX_BYTES).apply(info);
            // Preserve the status even if an error body stalls or exceeds the normal size limit.
            return BodySubscribers.mapping(BodySubscribers.ofInputStream(), stream -> {
                try { stream.close(); } catch (IOException ignored) {}
                return new byte[0];
            });
        });
        try {
            var response = future.get(60, TimeUnit.SECONDS);
            return checkReply(response.statusCode(), response.body());
        } finally {
            // The request timeout alone stops at headers. Bound the body wait too.
            future.cancel(true);
            client.shutdownNow();
        }
    }

    static boolean checkReply(int status, byte[] body) throws IOException {
        return switch (status) {
            case 400 -> throw new ProbeFailure("HTTP 400: Check model and request parameters.");
            case 401 -> throw new ProbeFailure("HTTP 401: Authentication failed.");
            case 403 -> throw new ProbeFailure("HTTP 403: Check model access permissions.");
            case 404 -> throw new ProbeFailure("HTTP 404: Check endpoint path and model ID.");
            case 429 -> throw new ProbeFailure("HTTP 429: Rate limited. Check quota and request frequency.");
            case 200 -> {
                try {
                    ChatReply.content(body);
                    yield true;
                } catch (ChatReply.Empty empty) {
                    throw new ProbeFailure("Connection failed. Empty response content.");
                } catch (ChatReply.Truncated truncated) {
                    throw new ProbeFailure("Connection failed. Output length limit reached.");
                } catch (IOException | RuntimeException malformed) {
                    yield false;
                }
            }
            default -> false;
        };
    }
}
