package dev.minebot.survival;

import dev.minebot.bot.BotId;
import dev.minebot.task.Step;
import dev.minebot.task.TaskSlot;
import dev.minebot.world.Observation;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LawPolicyTest {
    @Test void warningSurvivesStopAndCannotBeOverriddenByPermission() {
        var visitor = UUID.randomUUID();
        var landing = new BlockPos(1, 0, 0);
        var risk = Observation.local(Vec3.ZERO, Vec3.ZERO, "player support", Set.of(visitor), landing);
        var work = new Step("break", "pointed", 1);
        for (var stopped : List.of(true, false)) {
            var decision = LawPolicy.decide(risk, work, true, stopped);
            assertFalse(decision.allowed());
            assertEquals(Set.of(visitor), decision.warn());
            assertTrue(decision.landing().isEmpty());
        }
        var clear = Observation.local(Vec3.ZERO, Vec3.ZERO, "", Set.of(), landing);
        var escape = new Step("escape", "", 0);
        assertFalse(LawPolicy.decide(clear, work, false, false).allowed());
        assertFalse(LawPolicy.decide(clear, escape, true, true).allowed());
        assertEquals(landing, LawPolicy.decide(clear, escape, true, false).landing().orElseThrow());
        assertFalse(LawPolicy.decide(clear, new Step("attack", "monster", 0), true, false).allowed());
    }

    @Test void refusedAttackNeverReleasesStopOrWait() {
        var slot = new TaskSlot(new BotId(UUID.randomUUID()), () -> {});
        for (Runnable hold : List.<Runnable>of(slot::stop, slot::waitHere)) {
            hold.run();
            var saved = slot.outcome();
            for (var target : List.of("owner", "bystander", "zombie")) {
                var ticket = slot.begin(UUID.randomUUID());
                assertFalse(slot.accept(ticket, List.of(new Step("follow", "owner", 0),
                        new Step("attack", target, 1))));
                assertTrue(slot.pending().isEmpty());
                assertFalse(slot.accept(ticket, List.of(new Step("follow", "owner", 0))));
                slot.interrupt("damage");
                assertEquals(saved, slot.outcome());
            }
        }
    }
}
