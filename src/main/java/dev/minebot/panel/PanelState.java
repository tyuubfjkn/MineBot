package dev.minebot.panel;

import java.util.List;

/** Display data only. Setup authority never travels in a snapshot or network message. */
public record PanelState(boolean host, boolean lan, List<Entry> entries, boolean preparing,
                         String model, int modelLimit) {
    public PanelState {
        entries = List.copyOf(entries);
    }

    public static PanelState remote(List<Entry> entries) {
        return new PanelState(false, false, entries, false, "", 0);
    }

    public int online() { return (int) entries.stream().filter(Entry::online).count(); }
    public int alerts() { return (int) entries.stream().filter(Entry::alert).count(); }

    public record Entry(String name, String status, boolean online, boolean alert) {
        public Entry(String name, String status, boolean online) { this(name, status, online, false); }
    }
}
