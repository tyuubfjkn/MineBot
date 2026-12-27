package dev.minebot.bot;

import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.server.players.NameAndId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LocalIdentityTest {
    @Test void visitorBeforeAdmissionLeavesTheOfflineRenameRouteAvailable(@TempDir Path world) throws Exception {
        SharedConstants.tryDetectVersion();
        var owner = UUID.randomUUID();
        var file = LocalRegistration.open(world, owner, "MineBot");
        var identity = new BodyIdentity(world);
        identity.remember(new NameAndId(UUID.randomUUID(), "ＭＩＮＥＢＯＴ"));
        try (var profiles = ProfileStore.open(world)) {
            var registry = BotRegistry.load(file, world.getFileName().toString(), profiles, identity);
            var id = registry.localRoster(owner).keySet().iterator().next();
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(owner, "MineBot"));
            registry.renameLocal(owner, id, "Atlas").toCompletableFuture().join();
            assertEquals(id, registry.resolve(owner, "Atlas").getFirst());
            var internal = registry.binding(owner, id);
            identity.remember(new NameAndId(internal.body(), "DifferentName"));
            assertThrows(IllegalArgumentException.class, () -> registry.renameLocal(owner, id, "Third"));
        }
    }
}
