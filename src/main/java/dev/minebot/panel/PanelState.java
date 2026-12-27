package dev.minebot.panel;

import java.util.List;

/** Read-only display data. Only an in-process snapshot can grant host controls. */
public record PanelState(boolean host, boolean lan, List<PanelState.Entry> entries,
                         String work, String model, List<String> skins, Mode mode) {
    public enum Mode { NORMAL, PREPARING, RENAME_ONLY }

    public PanelState(boolean host, boolean lan, List<Entry> entries, String work, String model, List<String> skins) {
        this(host, lan, entries, work, model, skins, Mode.NORMAL);
    }

    public PanelState {
        entries = List.copyOf(entries);
        skins = List.copyOf(skins);
    }

    public record Entry(String name, String status, boolean online) {}
}
