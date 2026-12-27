package dev.minebot.compat;

import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.ProblemReporter;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyWorldApiTest {
    private final UUID host = UUID.randomUUID();

    @Test void onlyAnAbsentPlayerTagMayAdoptTheCurrentHost() {
        assertEquals(Optional.of(host), WorldApi.loadedOwner(null, host));
        var saved = new CompoundTag();
        assertTrue(WorldApi.loadedOwner(saved, host).isEmpty());
        saved.putString("UUID", host.toString());
        assertTrue(WorldApi.loadedOwner(saved, host).isEmpty());
        var other = UUID.randomUUID();
        saved.store("UUID", UUIDUtil.CODEC, other);
        assertEquals(Optional.of(other), WorldApi.loadedOwner(saved, host));
    }

    @Test void aPartialUuidDecodeCannotGrantOwnership() {
        var saved = new CompoundTag();
        int[] words = UUIDUtil.uuidToIntArray(host);
        saved.putIntArray("UUID", new int[]{words[0], words[1], words[2], words[3], 1});
        assertTrue(WorldApi.loadedOwner(saved, host).isEmpty());
    }

    @Test void aReportedInventoryProblemBlocksRestoreAndLogout() {
        var problems = new ProblemReporter.Collector();
        assertFalse(WorldApi.hasProblems(problems));
        problems.forChild(() -> "Inventory").report(() -> "unknown item");
        assertTrue(WorldApi.hasProblems(problems));
    }
}
