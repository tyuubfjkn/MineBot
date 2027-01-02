package dev.minebot.world;

import java.util.HashMap;
import java.util.Map;

/** One placed body. Count from the last notice, never from the last suppressed hit. */
final class DamageWindow {
    private record Notice(int tick, boolean low) {}
    private final Map<String, Notice> sent = new HashMap<>();

    boolean report(String reason, int tick, boolean low) {
        sent.values().removeIf(notice -> tick - notice.tick() >= 60);
        var previous = sent.get(reason);
        if (previous != null && (!low || previous.low())) return false;
        sent.put(reason, new Notice(tick, low));
        return true;
    }
}
