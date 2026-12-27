package dev.minebot.client;

import dev.minebot.panel.PanelProtocol;
import dev.minebot.panel.PanelState;
import dev.minebot.protocol.ProviderPair;
import dev.minebot.skin.SkinCatalog;
import java.util.regex.Pattern;
import net.minecraft.network.chat.Component;

/** Only fixed orders cross the connection. Local settings never become command text. */
final class PanelActions {
    // Match the local snapshot format before translation. Pass only the original text to HostControls.
    private static final String PREVIEW = "Preview · 10 min after confirmation · ";
    private static final Pattern ACTIVE = Pattern.compile("Active · ([0-9]+)s left · (.+)");
    private static final Pattern ENABLED = Pattern.compile("Enabled · ([0-9]{1,4}) left · (.+)");

    private PanelActions() {}

    static boolean allowed(Object original, Object current, PanelState state, boolean memory) {
        return original != null && original == current && state != null && state.host() == memory
                && (memory || !state.entries().isEmpty());
    }

    static boolean canOrder(PanelState state, String name) {
        return state != null && state.mode() == PanelState.Mode.NORMAL && PanelProtocol.validName(name);
    }

    static String command(PanelState state, int index, String name, String action, String value) {
        if (!canOrder(state, name)) return null;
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
        return state != null && state.host() && state.work().equals(displayed)
                && displayed.startsWith(PREVIEW) && displayed.length() > PREVIEW.length();
    }

    static boolean canTest(PanelState state, String endpoint, String model, String maskedKey, String limit) {
        if (state == null || !state.host() || !endpoint.isEmpty() || !model.isEmpty()
                || !maskedKey.isEmpty() || !limit.isEmpty()) return false;
        var active = ENABLED.matcher(state.model());
        return active.matches() && Integer.parseInt(active.group(1)) > 0 && !active.group(2).equals("Testing");
    }

    static boolean canDisable(PanelState state) {
        return state != null && state.host() && (state.model().equals("Starting") || ENABLED.matcher(state.model()).matches());
    }

    static Component workText(String work) {
        if (work.equals("Off")) return Component.translatable("minebot.work.off");
        if (work.startsWith(PREVIEW)) return Component.translatable("minebot.work.preview", work.substring(PREVIEW.length()));
        var active = ACTIVE.matcher(work);
        return active.matches() ? Component.translatable("minebot.work.active", active.group(1), active.group(2))
                : Component.literal(work);
    }

    static Component modelText(String model) {
        if (model.equals("Off")) return Component.translatable("minebot.model.off");
        if (model.equals("Starting")) return Component.translatable("minebot.model.starting");
        var active = ENABLED.matcher(model);
        if (!active.matches()) return Component.literal(model);
        Component status = switch (active.group(2)) {
            case "Testing" -> Component.translatable("minebot.model.testing");
            case "Configured, unverified" -> Component.translatable("minebot.model.unverified");
            case "Last request succeeded" -> Component.translatable("minebot.model.success");
            case "Authentication failed" -> Component.translatable("minebot.model.auth");
            case "Rate limited" -> Component.translatable("minebot.model.rate");
            case "Connection failed" -> Component.translatable("minebot.model.failed");
            default -> Component.literal(active.group(2));
        };
        return Component.translatable("minebot.model.enabled", active.group(1), status);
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
