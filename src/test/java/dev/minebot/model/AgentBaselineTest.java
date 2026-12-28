package dev.minebot.model;

import dev.minebot.command.Envelope;
import dev.minebot.world.Observation;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class AgentBaselineTest {
    @Test void legacyEnvelopeOnlyRecognizesTemplatesAndLosesTheSnapshot() {
        var sentence = new Envelope("Atlas", "附近安全吗？ 帮我看看。");
        var first = IntentInput.from(sentence, new Observation(Vec3.ZERO, Vec3.ZERO, 0, 0, Map.of()));
        var injured = IntentInput.from(sentence, new Observation(Vec3.ZERO, new Vec3(35, 40, 12), 1, 0, Map.of()));
        assertTrue(first.requiresClarification());
        assertEquals(first.modelMessage(), injured.modelMessage());
        assertFalse(IntentInput.from(new Envelope("Atlas", "Follow me.")).requiresClarification());
    }

    @Test void arbitraryTextIsNotAValidConnectionTest(@TempDir Path dir) throws Exception {
        var owner = UUID.randomUUID();
        try (var endpoint = new FakeEndpoint(FakeEndpoint.tls(dir));
             var client = ModelClient.local(owner, endpoint.url(), "fixture", UUID.randomUUID().toString(), 1,
                     () -> HttpClient.newBuilder().sslContext(endpoint.context), () -> 0)) {
            endpoint.replies.add(new FakeEndpoint.Reply(200,
                    "{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}", null, null));
            assertFalse(client.testConnection(owner).toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertEquals(0, client.remaining());
        }
    }
}
