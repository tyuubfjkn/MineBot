package dev.minebot.skill;

import dev.minebot.bot.BotId;
import dev.minebot.task.Ticket;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class DropLedgerTest {
    private final Ticket mine = new Ticket(new BotId(UUID.randomUUID()), 1, 1, UUID.randomUUID());
    private final DropLedger<String> ledger = new DropLedger<>(mine);
    private final UUID ore = UUID.randomUUID();

    @Test void deliverOnlyOnce() {
        ledger.spawn(mine, ore, "raw", 2);
        ledger.credit(mine, ore, 2);
        ledger.credit(mine, ore, 2);
        ledger.credit(mine, UUID.randomUUID(), 4);
        assertEquals(2, ledger.available("raw"));
        assertTrue(ledger.reserve("raw", 2));
        assertFalse(ledger.reserve("raw", 2));
        ledger.tossed();
        ledger.credit(mine, ore, 2);
        assertEquals(0, ledger.available("raw"));
        assertFalse(ledger.reserve("raw", 2));
    }

    @Test void partialFortunePickupAndAmbiguousResult() {
        ledger.spawn(mine, ore, "raw", 4);
        ledger.commitRoll("raw", 4);
        ledger.credit(new Ticket(mine.bot(), 2, 1, mine.requestId()), ore, 4);
        ledger.credit(mine, ore, 1);
        ledger.credit(mine, ore, 1);
        assertEquals(1, ledger.available("raw"));
        assertEquals(3, ledger.reserved().get("raw"));
        ledger.credit(mine, ore, 3);
        assertEquals(3, ledger.available("raw"));
        assertEquals(1, ledger.reserved().get("raw"));
        assertTrue(ledger.reserve("raw", 2));
        ledger.freeze();
        assertFalse(ledger.reserve("raw", 1));
    }

    @Test void fortuneKeepsTheUncertainCapacityUntilAllRealDropsArrive() {
        var more = UUID.randomUUID();
        ledger.spawn(mine, ore, "raw", 1);
        ledger.spawn(mine, more, "raw", 2);
        ledger.commitRoll("raw", 4);
        assertEquals(4, ledger.reserved().get("raw"));
        ledger.credit(mine, ore, 1);
        assertEquals(3, ledger.reserved().get("raw"));
        ledger.credit(mine, more, 2);
        assertEquals(0, ledger.reserved().getOrDefault("raw", 0));
        ledger.commitRoll("raw", 4);
        assertEquals(4, ledger.reserved().get("raw"), "Missing spawn released capacity");
    }
}
