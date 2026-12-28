package dev.minebot.command;

import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyScopeTest {
    private final UUID owner = UUID.randomUUID();
    private final UUID guest = UUID.randomUUID();
    private static final String TAIL = "MineBot {join}";
    private static final String COMMAND = "ai " + TAIL;

    @Test void nestedPacketCannotBorrowOrRenewTheOuterPermission() {
        LocalOrder.fromPacket(owner, COMMAND, () -> {
            LocalOrder.fromPacket(guest, COMMAND, () -> {
                assertFalse(LocalOrder.consume(owner, "ai " + TAIL));
                assertTrue(LocalOrder.consume(guest, "ai " + TAIL));
                assertFalse(LocalOrder.consume(guest, "ai " + TAIL));
            });
            assertFalse(LocalOrder.consume(guest, "ai " + TAIL));
            assertTrue(LocalOrder.consume(owner, "ai " + TAIL));
            LocalOrder.fromPacket(guest, COMMAND, () -> {});
            assertFalse(LocalOrder.consume(owner, "ai " + TAIL));
        });
        assertFalse(LocalOrder.consume(guest, "ai " + TAIL));
    }

    @Test void failedNestedPacketRestoresOnlyTheEnclosingPacket() {
        LocalOrder.fromPacket(owner, COMMAND, () -> {
            assertThrows(IllegalArgumentException.class, () ->
                    LocalOrder.fromPacket(guest, COMMAND, () -> { throw new IllegalArgumentException(); }));
            assertFalse(LocalOrder.consume(guest, "ai " + TAIL));
            assertFalse(LocalOrder.consume(owner, "ai MineBot {leave}"));
            assertTrue(LocalOrder.consume(owner, "ai " + TAIL));
        });
    }

    @Test void failedPacketDiscardsUnusedPermissionAndAllowsAFreshOrder() {
        var failure = new IllegalArgumentException();
        assertSame(failure, assertThrows(IllegalArgumentException.class, () ->
                LocalOrder.fromPacket(owner, COMMAND, () -> { throw failure; })));
        assertFalse(LocalOrder.consume(owner, "ai " + TAIL));
        LocalOrder.fromPacket(owner, COMMAND, () -> assertTrue(LocalOrder.consume(owner, "ai " + TAIL)));
    }

    @Test void newAndReusedThreadsHaveNoAuthorityOutsideTheirOwnPackets() throws Exception {
        try (var worker = Executors.newSingleThreadExecutor()) {
            LocalOrder.fromPacket(owner, COMMAND, () -> {
                var attempt = worker.submit(() -> {
                    assertFalse(LocalOrder.consume(owner, "ai " + TAIL));
                    LocalOrder.fromPacket(guest, COMMAND, () -> {});
                });
                assertDoesNotThrow(() -> { attempt.get(); });
                assertTrue(LocalOrder.consume(owner, "ai " + TAIL));
            });
            assertFalse(worker.submit(() -> LocalOrder.consume(guest, "ai " + TAIL)).get());
        }
    }

    @Test void nestedCallsMaskOneIdentityWhileOtherBindingsStayIntact() {
        var player = ScopedValue.<Object>newInstance();
        var loot = ScopedValue.<Object>newInstance();
        var stack = new Object();
        var empty = new Object();
        assertFalse(player.isBound());
        assertThrows(NoSuchElementException.class, player::get);
        ScopedValue.where(player, owner).run(() -> {
            assertFalse(loot.isBound());
            ScopedValue.where(loot, stack).run(() -> {
                assertSame(empty, ScopedValue.where(loot, empty).call(loot::get));
                assertSame(stack, loot.get());
                assertThrows(IllegalStateException.class, () -> ScopedValue.where(loot, empty).call(() -> {
                    assertSame(owner, player.get());
                    assertSame(empty, loot.get());
                    throw new IllegalStateException();
                }));
                assertSame(stack, loot.get());
            });
            assertFalse(loot.isBound());
            assertSame(owner, player.get());
        });
        assertFalse(player.isBound());
        assertThrows(NoSuchElementException.class, loot::get);
    }
}
