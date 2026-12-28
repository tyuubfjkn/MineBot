package dev.minebot.model;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AgentBudgetTest {
    @Test void loweringRaisingAndRotatingTheProviderNeverResetUsedAllowance() {
        var owner = UUID.randomUUID();
        var budget = new Budget(3);
        for (int i = 0; i < 2; i++) assertTrue(budget.tryAcquire(owner, UUID.randomUUID()));
        budget.limit(1);
        assertEquals(0, budget.remaining());
        assertFalse(budget.tryAcquire(owner, UUID.randomUUID()));
        for (int invalid : new int[] {0, 1001, -1}) assertThrows(IllegalArgumentException.class, () -> budget.limit(invalid));
        assertEquals(1, budget.limit());
        for (String model : new String[]{"v1", "v2"}) {
            try (var rotated = ModelClient.local(owner, "https://127.0.0.1/v1/chat/completions",
                    model, UUID.randomUUID().toString(), budget)) {
                rotated.limit(4);
                assertEquals(2, rotated.used());
                assertEquals(2, rotated.remaining());
            }
        }
        assertTrue(budget.tryAcquire(owner, UUID.randomUUID()));
        assertEquals(3, budget.used());
    }
}
