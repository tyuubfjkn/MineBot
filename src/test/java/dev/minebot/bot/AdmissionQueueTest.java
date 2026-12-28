package dev.minebot.bot;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AdmissionQueueTest {
    @Test void aFullRosterIsDeduplicatedBoundedAndCancellableWithoutTouchingOtherOwners() {
        var queue = new AdmissionQueue();
        var owner = UUID.randomUUID();
        var other = UUID.randomUUID();
        List<BotId> bots = java.util.stream.IntStream.range(0, 255)
                .mapToObj(i -> new BotId(new UUID(1, i))).toList();
        var last = new BotId(UUID.randomUUID());
        for (var id : bots) {
            assertTrue(queue.offer(owner, id));
            assertFalse(queue.offer(owner, id));
        }
        queue.offer(other, last);
        var started = new ArrayList<BotId>();
        queue.advance((who, id) -> started.add(id));
        assertEquals(bots.subList(0, 2), started);
        assertTrue(queue.contains(bots.get(2)));
        queue.cancel(owner);
        assertFalse(queue.contains(bots.get(254)));
        queue.advance((who, id) -> started.add(id));
        assertEquals(List.of(bots.getFirst(), bots.get(1), last), started);
    }

    @Test void cancellingMidBatchTakesEffectBeforeSecondAdmission() {
        var queue = new AdmissionQueue();
        var owner = UUID.randomUUID();
        var first = new BotId(UUID.randomUUID());
        var second = new BotId(UUID.randomUUID());
        queue.offer(owner, first);
        queue.offer(owner, second);
        queue.advance((who, id) -> {
            assertEquals(first, id);
            queue.remove(second);
        });
        assertFalse(queue.contains(second));
    }
}
