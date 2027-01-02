package dev.minebot.world;

import java.util.HashMap;
import java.util.Map;

/** One placed body. Count from the last notice, never from the last suppressed hit. */
final class DamageWindow {
    private final Map<String, Integer> sent = new HashMap<>();
    private boolean lowReported;

    /** A heal ends the low-health episode even if no damage arrived during recovery. */
    boolean observeHealth(boolean low) {
        if (!low) lowReported = false;
        return lowReported;
    }

    boolean report(String reason, int tick, boolean low) {
        sent.values().removeIf(previous -> tick - previous >= 60);
        boolean escalation = low && !lowReported;
        lowReported = low;
        if (!escalation && sent.containsKey(reason)) return false;
        sent.put(reason, tick);
        return true;
    }
}
