package dev.minebot.skill;

import static org.junit.jupiter.api.Assertions.*;

import dev.minebot.bot.BotId;
import dev.minebot.task.Step;
import dev.minebot.task.TaskSlot;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

final class BridgePreviewTest {
    private final UUID owner = UUID.randomUUID();
    private final TaskSlot slot = new TaskSlot(new BotId(UUID.randomUUID()), () -> {});

    private BridgePreview preview() {
        var ticket = slot.begin(UUID.randomUUID());
        assertTrue(slot.accept(ticket, List.of(new Step("bridge", "pointed", 3))));
        assertTrue(slot.awaitConfirmation(ticket));
        return new BridgePreview(owner, ticket, new BlockPos(5, 10, 1), new BlockPos(5, 10, 3), Direction.SOUTH, 3, 100);
    }

    @Test void confirmLatestOnly() {
        var old = preview();
        var current = preview();
        assertFalse(old.confirm(slot, owner, old.ticket(), 101));
        assertFalse(current.confirm(slot, owner, old.ticket(), 101));
        assertFalse(current.confirm(slot, UUID.randomUUID(), current.ticket(), 102));
        assertFalse(slot.isCurrent(current.ticket()));
        assertTrue(current.confirm(slot, owner, current.ticket(), 100 + 29_999));
        assertTrue(slot.isCurrent(current.ticket()));
        assertFalse(current.confirm(slot, owner, current.ticket(), 100 + 29_999));
        var expired = preview();
        assertFalse(expired.confirm(slot, owner, expired.ticket(), 100 + 30_001));
        assertFalse(slot.isCurrent(expired.ticket()));
        var revoked = preview();
        slot.stop();
        assertFalse(revoked.confirm(slot, owner, revoked.ticket(), 105));
    }
}
