package dev.minebot.model;

import java.util.EnumSet;
import java.util.List;
import dev.minebot.model.WorldSummary.Event;

/** One clock per shared task. Only advance on active game ticks; elapsed wall time is never replayed. */
public final class FeedbackScheduler {
    private final EnumSet<Event> events = EnumSet.noneOf(Event.class);
    private long active, next = 200, lastEvent = -40;
    private int period = 200;
    private boolean immediate = true;

    public void interval(int seconds) {
        if (seconds < 5 || seconds > 60) throw new IllegalArgumentException("Expected 5–60 seconds.");
        period = seconds * 20;
        next = active + period;
    }

    public void advance() { active++; }
    public void event(Event event) { events.add(event); }
    public void nextSegment() { immediate = true; }
    public List<Event> events() { return List.copyOf(events); }

    public boolean due() {
        return immediate || active >= next || !events.isEmpty() && active - lastEvent >= 40;
    }

    public void sent() {
        if (active >= next) next += (1 + (active - next) / period) * period;
        if (!events.isEmpty()) lastEvent = active;
        events.clear();
        immediate = false;
    }
}
