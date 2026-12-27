package dev.minebot.client;

import dev.minebot.panel.PanelProtocol;
import dev.minebot.panel.PanelState;
import dev.minebot.protocol.ProviderPair;
import dev.minebot.skin.SkinCatalog;

/** Only fixed orders cross the connection. Local settings never become command text. */
final class PanelActions {
    private PanelActions() {}

    static boolean allowed(Object original, Object current, PanelState state, boolean memory) {
        return original != null && original == current && state != null && state.host() == memory
                && (memory || !state.entries().isEmpty());
    }

    static String command(PanelState state, int index, String name, String action, String value) {
        if (state == null || !PanelProtocol.validName(name)) return null;
        if (state.entries().isEmpty()) {
            if (!state.host() || index != 0 || !action.equals("join")) return null;
        } else if (index < 0 || index >= state.entries().size() || !name.equals(state.entries().get(index).name())) {
            return null;
        }
        String order = switch (action) {
            case "join", "leave", "wait", "status", "follow", "stop" -> action;
            case "rename" -> state.host() && state.entries().get(index).online() && PanelProtocol.validName(value)
                    ? "rename " + value : null;
            case "skin set" -> state.host() && SkinCatalog.valid(value) && state.skins().contains(value)
                    ? "skin set " + value : null;
            case "skin reset" -> state.host() ? action : null;
            default -> null;
        };
        return order == null ? null : "ai " + name + " {" + order + "}";
    }

    static boolean canConfirm(PanelState state, String displayed) {
        return state != null && state.host() && state.work().startsWith("Preview") && state.work().equals(displayed);
    }

    static boolean review(String endpoint, String model, String key, String limit) {
        try {
            ProviderPair.temporary(endpoint, model, key);
            return limit.matches("[1-9][0-9]{0,3}") && Integer.parseInt(limit) <= 1000;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
