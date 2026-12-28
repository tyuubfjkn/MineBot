package dev.minebot.bot;

import dev.minebot.bot.BodySave.Death;
import dev.minebot.bot.BodySave.Mode;
import dev.minebot.bot.BotRegistry.Binding;
import dev.minebot.bot.BotRegistry.Camp;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Simulate one owner's full roster dying together. Disk completions arrive in reverse order. */
class RespawnScaleTest {
    @Test void serializesAll255DeathsAndIgnoresRepeatedCallbacks(@TempDir Path world) {
        var owner = new UUID(1, 0);
        var camp = new Camp("minecraft:overworld", 0, 64, 0);
        var team = new ArrayList<Binding>();
        var deaths = new HashMap<BotId, Death>();
        var pending = new HashMap<BotId, CompletableFuture<Void>>();
        var admitted = new ArrayList<BotId>();
        var access = new RespawnCoordinator.Access(b -> true, b -> true, (issuer, id) -> {
            assertEquals(owner, issuer);
            assertFalse(admitted.contains(id), "Duplicate admission");
            admitted.add(id);
        }, id -> !admitted.contains(id), (b, text) -> {}, () -> false);
        var coordinator = new RespawnCoordinator(world, new RespawnCoordinator.Snapshot(Map.of()),
                Runnable::run, pending, access);
        for (int n = 1; n <= 255; n++) {
            var id = new BotId(new UUID(2, n));
            var binding = new Binding(id, owner, new UUID(3, n), "MB-" + n, camp);
            team.add(binding);
            var death = new Death(new UUID(4, n), Mode.AUTO);
            deaths.put(id, death);
            coordinator.onDeath(binding, death);
            coordinator.onDeath(binding, death);
            assertTrue(coordinator.waiting(id));
        }
        coordinator.tick();
        assertTrue(admitted.isEmpty(), "Admitted a body before logout");
        for (var binding : team.reversed()) {
            var id = binding.id();
            pending.put(id, coordinator.afterRelease(id, new CompletableFuture<>()));
            if (binding != team.getFirst()) pending.get(id).complete(null);
        }
        coordinator.tick();
        assertTrue(admitted.isEmpty(), "An earlier death still awaits its save");
        pending.get(team.getFirst().id()).complete(null);
        for (int index = 0; index < team.size(); index++) {
            var binding = team.get(index);
            var id = binding.id();
            coordinator.tick();
            assertEquals(index + 1, admitted.size());
            assertEquals(id, admitted.get(index));
            coordinator.starting(binding);
            coordinator.tick();
            assertEquals(index + 1, admitted.size(), "Concurrent placement at the owner's spawn");
            coordinator.placed(id, "");
            coordinator.placed(id, "");
            coordinator.onDeath(binding, deaths.get(id));
            assertTrue(coordinator.status(id).isEmpty(), "Duplicate death requeued a placed body");
        }
        coordinator.tick();
        assertEquals(team.stream().map(Binding::id).toList(), admitted);
        coordinator.close();
    }
}
