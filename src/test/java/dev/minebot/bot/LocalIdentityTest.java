package dev.minebot.bot;

import dev.minebot.bot.BotRegistry.Binding;
import dev.minebot.bot.BotRegistry.Verdict;
import dev.minebot.command.Order;
import dev.minebot.mixin.CachedProfiles;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.server.players.NameAndId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class LocalIdentityTest {
    @Test void explicitNicknameSharesTheAccountNameWithoutChangingWhoOwnsTheSlot(@TempDir Path world) throws Exception {
        SharedConstants.tryDetectVersion();
        var host = new NameAndId(UUID.randomUUID(), "ProbeHost");
        var file = LocalRegistration.open(world, host.id(), "MineBot");
        var guard = new BotRegistry.IdentityGuard() {
            @Override public Verdict check(Binding b, String name) {
                return BodyIdentity.conflict(host, b, name) ? Verdict.CONFLICT : Verdict.VERIFIED;
            }

            @Override public Verdict checkAlias(Binding b, String alias) {
                return new BodyIdentity.Names(b, alias, host).conflict(host) ? Verdict.CONFLICT : Verdict.VERIFIED;
            }
        };
        try (var profiles = ProfileStore.open(world)) {
            var registry = BotRegistry.load(file, world.getFileName().toString(), profiles, guard);
            var rename = Order.parse("bot rename MineBot ProbeHost");
            var id = registry.resolve(host.id(), rename.selector()).getFirst();
            var internal = registry.binding(host.id(), id);
            registry.renameAsync(host.id(), id, rename.value()).toCompletableFuture().join();
            var limit = Order.parse("admin limit ProbeHost 4");
            assertEquals(host.name(), limit.selector());
            registry.setLimit(host.id(), Integer.parseInt(limit.value())).toCompletableFuture().join();
            var status = Order.parse("bot status ProbeHost");
            assertEquals(List.of(id), registry.resolve(host.id(), status.selector()));
            assertEquals(4, registry.limit(host.id()));
            assertEquals(internal, registry.binding(host.id(), id));
            assertThrows(IllegalArgumentException.class, () -> registry.resolve(UUID.randomUUID(), status.selector()));
            registry.renameAsync(host.id(), id, null).toCompletableFuture().join();
            assertThrows(IllegalArgumentException.class, () -> registry.create(host.id(), host.name()));
        }
    }

    @Test void ownerExceptionNeverCoversAVisitorAnOldNameOrTheSyntheticIdentity(@TempDir Path world) {
        var host = new NameAndId(UUID.randomUUID(), "ProbeHost");
        var b = LocalRegistration.create(host.id(), "Atlas");
        var names = new BodyIdentity.Names(b, "probehost", host);
        assertFalse(names.conflict(host));
        assertTrue(BodyIdentity.conflict(host, b, "probehost"), "registration and visitor checks stay strict");
        var stranger = new NameAndId(UUID.randomUUID(), "ＰＲＯＢＥＨＯＳＴ");
        assertTrue(names.conflict(stranger));
        assertTrue(names.conflict(new NameAndId(b.body(), "Other")));
        assertTrue(names.conflict(new NameAndId(host.id(), b.name())));
        assertTrue(new BodyIdentity.Names(b, host.name(), stranger).conflict(host));
        assertTrue(new BodyIdentity.Names(b, "OldName", host).conflict(new NameAndId(host.id(), "OldName")));
        var reserved = new NameAndId(host.id(), "MB-Other");
        assertTrue(new BodyIdentity.Names(b, reserved.name(), reserved).conflict(reserved));

        var identity = new BodyIdentity(world);
        identity.remember(host);
        assertFalse(identity.departedConflict(names));
        assertTrue(identity.departedConflict(new BodyIdentity.Names(b, "probehost", null)));
        identity.remember(stranger);
        identity.remember(host);
        assertTrue(identity.departedConflict(names), "the real owner's return cannot erase a guest collision");
    }

    @Test void cachedNicknameRequiresTheVerifiedOwnersExactProfileEntry() {
        var host = new NameAndId(UUID.randomUUID(), "ProbeHost");
        var b = LocalRegistration.create(host.id(), "Atlas");
        var names = new BodyIdentity.Names(b, "probehost", host);
        var cache = new CachedProfiles() {
            final Map<String, Object> byName = new HashMap<>();
            final Map<UUID, Object> byId = new HashMap<>();
            @Override public Map<String, ?> minebot$names() { return byName; }
            @Override public Map<UUID, ?> minebot$ids() { return byId; }
        };
        Object profile = new Object();
        cache.byName.put("probehost", profile);
        assertTrue(names.cacheConflict(cache));
        cache.byId.put(host.id(), new Object());
        assertTrue(names.cacheConflict(cache));
        cache.byId.put(host.id(), profile);
        assertFalse(names.cacheConflict(cache));
        assertTrue(new BodyIdentity.Names(b, "probehost", null).cacheConflict(cache));
        assertTrue(new BodyIdentity.Names(b, "probehost", new NameAndId(host.id(), "NewName")).cacheConflict(cache));
        cache.byName.put(BotRegistry.key(b.name()), profile);
        assertTrue(names.cacheConflict(cache), "owner cannot claim the internal name");
        var synthetic = new Object();
        cache.byName.put(BotRegistry.key(b.name()), synthetic);
        cache.byId.put(b.body(), synthetic);
        assertFalse(names.cacheConflict(cache));
        cache.byName.put("probehost", synthetic);
        assertTrue(names.cacheConflict(cache), "the synthetic cache entry cannot vouch for the owner's name");
    }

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
