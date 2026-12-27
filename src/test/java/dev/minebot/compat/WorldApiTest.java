package dev.minebot.compat;

import net.minecraft.util.ProblemReporter;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorldApiTest {
    @Test void detectsReportedInventoryProblems() {
        var problems = new ProblemReporter.Collector();
        assertFalse(WorldApi.hasProblems(problems));
        problems.forChild(() -> "Inventory").report(() -> "unknown item");
        assertTrue(WorldApi.hasProblems(problems));
    }
}
