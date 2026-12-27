package dev.minebot.compat;

import net.minecraft.nbt.StringTag;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.storage.TagValueInput;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorldApiTest {
    @Test void detectsReportedInventoryProblems() {
        var problems = new ProblemReporter.Collector();
        assertFalse(WorldApi.hasProblems(problems));
        problems.forChild(() -> "Inventory")
                .report(new TagValueInput.UnexpectedNonNumberProblem("Slot", StringTag.TYPE));
        assertTrue(WorldApi.hasProblems(problems));
    }
}
