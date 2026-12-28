package dev.minebot.model;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Loopback-only, real TLS. The ephemeral issuer is trusted only by this test's client. */
public final class FakeEndpoint implements AutoCloseable {
    record Request(String method, String bearer, String body) {}
    record Reply(int code, byte[] body, String location, CountDownLatch gate, long declaredLength) {
        Reply(int code, String body, String location, CountDownLatch gate, long declaredLength) {
            this(code, body.getBytes(UTF_8), location, gate, declaredLength);
        }
        Reply(int code, String body, String location, CountDownLatch gate) {
            this(code, body, location, gate, 0);
        }
    }
    final BlockingQueue<Request> requests = new LinkedBlockingQueue<>();
    final BlockingQueue<Reply> replies = new LinkedBlockingQueue<>();
    final HttpsServer server;
    final SSLContext context;

    public FakeEndpoint(Path temp) throws Exception {
        this(tls(temp));
    }

    public ModelClient local(UUID owner, int limit) {
        return ModelClient.local(owner, url(), "fixture", UUID.randomUUID().toString(), limit,
                () -> HttpClient.newBuilder().sslContext(context), () -> 0);
    }

    public void reply(int code, String body, CountDownLatch gate) {
        replies.add(new Reply(code, body, null, gate));
    }

    static SSLContext tls(Path dir) throws Exception {
        var file = dir.resolve("fixture.p12");
        var password = UUID.randomUUID().toString();
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "loopback", "-keystore", file.toString(), "-storetype", "PKCS12",
                "-storepass", password, "-keyalg", "EC", "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1")
                .redirectErrorStream(true).start();
        if (process.waitFor() != 0) throw new IllegalStateException("Cannot prepare test certificate");
        var store = KeyStore.getInstance(file.toFile(), password.toCharArray());
        var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, password.toCharArray());
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        var tls = SSLContext.getInstance("TLS");
        tls.init(keys.getKeyManagers(), trust.getTrustManagers(), null);
        return tls;
    }

    FakeEndpoint(SSLContext context) throws Exception {
        this.context = context;
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(context));
        server.setExecutor(Thread::startVirtualThread);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestHeaders().getFirst("Authorization"),
                        new String(exchange.getRequestBody().readAllBytes(), UTF_8)));
                var reply = replies.remove();
                if (reply.location != null) exchange.getResponseHeaders().set("Location", reply.location);
                exchange.sendResponseHeaders(reply.code, reply.declaredLength);
                if (reply.gate != null) {
                    exchange.getResponseBody().flush();
                    try { reply.gate.await(10, TimeUnit.SECONDS); }
                    catch (InterruptedException ignored) { return; }
                }
                exchange.getResponseBody().write(reply.body);
            }
        });
        server.start();
    }

    String url() {
        return "https://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions";
    }

    @Override public void close() { server.stop(0); }
}
