package dev.minebot.world;

import dev.minebot.bot.BotId;
import dev.minebot.task.Step;
import dev.minebot.task.TaskSlot;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LocalWorkAreaTest {
    private static final String WORLD = "minecraft:overworld";
    private static final long TEN_MINUTES = 600_000_000_000L;
    private final AtomicLong clock = new AtomicLong();
    private final UUID owner = UUID.randomUUID();
    private final Object session = new Object();
    private final BotId id = new BotId(UUID.randomUUID());
    private final TaskSlot slot = new TaskSlot(id, () -> {});
    private final LinkedHashMap<BotId, String> names = new LinkedHashMap<>(Map.of(id, "MineBot"));
    private final LocalWorkArea<Object> area = new LocalWorkArea<>(clock::get, bot -> {
        if (id.equals(bot)) slot.revokeWork();
    }, s -> names);

    private void preview() {
        area.preview(session, owner, WORLD, BlockPos.ZERO);
    }

    @Test void fixedBoundsAndExpiry() {
        var center = new BlockPos.MutableBlockPos(-3, 62, 25);
        assertEquals("Off", area.status());
        String text = area.preview(session, owner, WORLD, center);
        for (var field : List.of("Preview", WORLD, "-3, 62, 25", "X -19..13", "Y 46..78", "Z 9..41",
                "10 min", "MineBot")) assertTrue(text.contains(field), text);
        assertFalse(area.permits(session, owner, WORLD, id, center));
        center.set(100, 100, 100);
        clock.addAndGet(2_000_000_000L);
        area.confirm(session, owner, WORLD);
        assertTrue(area.status().startsWith("Active"));
        assertFalse(area.permits(session, owner, WORLD, id, center));
        assertTrue(area.permits(session, owner, WORLD, id, new BlockPos(-19, 46, 9)));
        assertTrue(area.permits(session, owner, WORLD, id, new BlockPos(13, 78, 41)));
        for (var side : List.of(new BlockPos(-20, 62, 25), new BlockPos(14, 62, 25),
                new BlockPos(-3, 45, 25), new BlockPos(-3, 79, 25),
                new BlockPos(-3, 62, 8), new BlockPos(-3, 62, 42)))
            assertFalse(area.permits(session, owner, WORLD, id, side));
        var pos = new BlockPos(-3, 62, 25);
        clock.addAndGet(TEN_MINUTES - 1);
        assertTrue(area.permits(session, owner, WORLD, id, pos));
        clock.incrementAndGet();
        assertFalse(area.permits(session, owner, WORLD, id, pos), "No tick during a pause");
        assertEquals("Off", area.status());
    }

    @Test void freezeDoesNotExtendThePermitOrReauthorizeOnThaw() {
        var next = new BotId(UUID.randomUUID());
        names.put(next, "Nova");
        preview();
        area.confirm(session, owner, WORLD);
        clock.addAndGet(TEN_MINUTES - 1);
        names.remove(next);
        area.remove(next);
        names.put(next, "Nova");
        assertFalse(area.permits(session, owner, WORLD, next, BlockPos.ZERO));
        assertFalse(area.status().contains("Nova"));
        assertTrue(area.permits(session, owner, WORLD, id, BlockPos.ZERO));
        clock.incrementAndGet();
        assertFalse(area.permits(session, owner, WORLD, id, BlockPos.ZERO));
        preview();
        area.remove(next);
        assertThrows(IllegalArgumentException.class, () -> area.confirm(session, owner, WORLD));
    }

    @Test void oldPreviewCannotRegrant() {
        preview();
        area.revoke();
        assertThrows(IllegalArgumentException.class, () -> area.confirm(session, owner, WORLD));
        preview();
        clock.addAndGet(TEN_MINUTES);
        assertThrows(IllegalArgumentException.class, () -> area.confirm(session, owner, WORLD));
        preview();
        area.confirm(session, owner, WORLD);
        clock.addAndGet(TEN_MINUTES - 1);
        assertThrows(IllegalArgumentException.class, () -> area.confirm(session, owner, WORLD));
        assertTrue(area.permits(session, owner, WORLD, id, BlockPos.ZERO));
        clock.incrementAndGet();
        assertThrows(IllegalArgumentException.class, () -> area.confirm(session, owner, WORLD));
        assertFalse(area.permits(session, owner, WORLD, id, BlockPos.ZERO));
    }

    @Test void onlyPreviewedIdsInOriginalWorldAndOwnerSession() {
        var added = new BotId(UUID.randomUUID());
        preview();
        assertThrows(IllegalArgumentException.class, () -> area.confirm(new Object(), owner, WORLD));
        assertThrows(IllegalArgumentException.class, () -> area.confirm(session, UUID.randomUUID(), WORLD));
        assertThrows(IllegalArgumentException.class, () -> area.confirm(session, owner, "other:world"));
        area.confirm(session, owner, WORLD);
        names.clear();
        names.put(added, "MineBot");
        assertTrue(area.permits(session, owner, WORLD, id, BlockPos.ZERO));
        assertFalse(area.permits(session, owner, WORLD, added, BlockPos.ZERO));
        assertFalse(area.permits(new Object(), owner, WORLD, id, BlockPos.ZERO));
        assertFalse(area.permits(session, UUID.randomUUID(), WORLD, id, BlockPos.ZERO));
        assertFalse(area.permits(session, owner, "other:world", id, BlockPos.ZERO));
        area.tick(s -> false);
        assertFalse(area.permits(session, owner, WORLD, id, BlockPos.ZERO));
    }

    @Test void noOldTicketSurvivesExpiryResetOrGrant() {
        var mine = List.of(new Step("mine_iron", "pointed", 1));
        var off = slot.begin(UUID.randomUUID());
        assertTrue(slot.trackTarget(off, () -> {}));
        preview();
        area.confirm(session, owner, WORLD);
        assertFalse(slot.accept(off, mine));
        var before = slot.begin(UUID.randomUUID());
        assertTrue(slot.accept(before, mine));
        clock.addAndGet(TEN_MINUTES);
        area.tick(s -> true);
        assertFalse(slot.isCurrent(before));
        preview();
        var delayed = slot.begin(UUID.randomUUID());
        assertTrue(slot.trackTarget(delayed, () -> {}));
        area.confirm(session, owner, WORLD);
        assertFalse(slot.accept(delayed, mine));
        var fresh = slot.begin(UUID.randomUUID());
        assertTrue(slot.accept(fresh, mine));
        preview();
        assertFalse(slot.isCurrent(fresh));
        assertFalse(area.permits(session, owner, WORLD, id, BlockPos.ZERO));
        area.confirm(session, owner, WORLD);
        assertFalse(slot.isCurrent(fresh));
    }

    @Test void renamedCompanionAndReuseOfDisplayedNameRequireAnotherPreview() {
        preview();
        names.put(id, "Atlas");
        var added = new BotId(UUID.randomUUID());
        names.put(added, "MineBot");
        assertThrows(IllegalArgumentException.class, () -> area.confirm(session, owner, WORLD));
        assertEquals("Off", area.status());
        assertFalse(area.permits(session, owner, WORLD, id, BlockPos.ZERO));
        names.clear();
        names.put(id, "MineBot");
        assertThrows(IllegalArgumentException.class, () -> area.confirm(session, owner, WORLD));
    }

    @Test void fullNamesAndStableSlotOrderMatterEvenWhenLabelsLookTheSame() {
        var other = new BotId(UUID.randomUUID());
        String prefix = "x".repeat(24);
        names.put(id, prefix + "1");
        names.put(other, prefix + "2");
        var shown = area.preview(session, owner, WORLD, BlockPos.ZERO);
        names.put(id, prefix + "3");
        assertThrows(IllegalArgumentException.class, () -> area.confirm(session, owner, WORLD));
        var next = area.preview(session, owner, WORLD, BlockPos.ZERO);
        assertTrue(next.contains(prefix + "…"));
        assertNotEquals(shown, next);
        names.putFirst(other, prefix + "2");
        assertThrows(IllegalArgumentException.class, () -> area.confirm(session, owner, WORLD));
        preview();
        names.remove(id);
        names.put(new BotId(UUID.randomUUID()), prefix + "3");
        assertThrows(IllegalArgumentException.class, () -> area.confirm(session, owner, WORLD));
    }

    @Test void reentrantRenameDuringGrantCleanupCannotAuthorizeTheWrongName() {
        preview();
        var pending = slot.begin(UUID.randomUUID());
        assertTrue(slot.onDiscard(pending, () -> names.put(id, "Atlas")));
        assertThrows(IllegalArgumentException.class, () -> area.confirm(session, owner, WORLD));
        assertEquals("Off", area.status());
    }

    @Test void rosterLossDuringPreviewCannotBeUndoneByRestoringTheName() {
        preview();
        names.clear();
        area.tick(s -> true);
        assertEquals("Off", area.status());
        names.put(id, "MineBot");
        assertThrows(IllegalArgumentException.class, () -> area.confirm(session, owner, WORLD));
        preview();
        area.confirm(session, owner, WORLD);
        assertTrue(area.permits(session, owner, WORLD, id, BlockPos.ZERO));
    }

    @Test void workerCannotChangeGrantBeforeServerThreadCleanup() throws InterruptedException {
        preview();
        area.confirm(session, owner, WORLD);
        var failure = new AtomicReference<Throwable>();
        Thread.startVirtualThread(() -> {
            try { area.revoke(); } catch (Throwable error) { failure.set(error); }
        }).join();
        assertInstanceOf(IllegalStateException.class, failure.get());
        assertTrue(area.permits(session, owner, WORLD, id, BlockPos.ZERO));
    }

    @Test void revokeDuringGrantCleanupWins() {
        var delayed = slot.begin(UUID.randomUUID());
        assertTrue(slot.onDiscard(delayed, area::revoke));
        preview();
        assertThrows(IllegalArgumentException.class, () -> area.confirm(session, owner, WORLD));
        assertTrue(slot.pending().isEmpty());
        assertEquals("Off", area.status());
        assertFalse(area.permits(session, owner, WORLD, id, BlockPos.ZERO));
    }
}
