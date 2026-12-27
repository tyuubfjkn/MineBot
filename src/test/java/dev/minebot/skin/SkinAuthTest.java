package dev.minebot.skin;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.GameProfileRepository;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.server.Services;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class SkinAuthTest {
    private final GameProfile fox = new GameProfile(new UUID(0, 31), "ExampleFox");

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void forwardsUuidAndSecureFlagAndUnwrapsProfile(boolean secure) {
        var requestedIds = new ArrayList<UUID>();
        var sessions = stub(SkinAuthFixture.SESSION_TYPE, (proxy, method, args) -> {
            assertEquals("fetchProfile", method.getName());
            requestedIds.add((UUID) args[0]);
            assertEquals(secure, args[1]);
            return SkinAuthFixture.result(fox);
        });
        var auth = SkinAuth.from(new Services(sessions, null, null, null, null));

        assertSame(fox, auth.fetchProfile(fox.id(), secure));
        assertEquals(List.of(fox.id()), requestedIds);
    }

    @Test void mapsCanonicalNameAndIdAndPreservesMissingName() {
        var requestedNames = new ArrayList<String>();
        var names = stub(GameProfileRepository.class, (proxy, method, args) -> {
            assertEquals("findProfileByName", method.getName());
            var name = (String) args[0];
            requestedNames.add(name);
            return switch (name) {
                case "examplefox" -> Optional.of(SkinAuthFixture.entry(fox));
                case "Missing" -> Optional.empty();
                default -> fail("Unexpected name " + name);
            };
        });
        var auth = SkinAuth.from(new Services(null, null, names, null, null));

        assertEquals(Optional.of(new SkinAuth.Source(fox.id(), fox.name())), auth.findProfileByName("examplefox"));
        assertTrue(auth.findProfileByName("Missing").isEmpty());
        assertEquals(List.of("examplefox", "Missing"), requestedNames);
    }

    @Test void preservesMissingProfile() {
        var missing = new UUID(0, 32);
        var requestedIds = new ArrayList<UUID>();
        var sessions = stub(SkinAuthFixture.SESSION_TYPE, (proxy, method, args) -> {
            assertEquals("fetchProfile", method.getName());
            requestedIds.add((UUID) args[0]);
            assertEquals(true, args[1]);
            return null;
        });
        var auth = SkinAuth.from(new Services(sessions, null, null, null, null));

        assertNull(auth.fetchProfile(missing, true));
        assertEquals(List.of(missing), requestedIds);
    }

    private static <T> T stub(Class<T> api, InvocationHandler handler) {
        return api.cast(Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[]{api}, handler));
    }
}
