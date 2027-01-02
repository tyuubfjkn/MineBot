package dev.minebot.client;

import dev.minebot.model.ModelClient;
import dev.minebot.panel.PanelState;
import dev.minebot.protocol.ProviderPair;
import java.util.regex.Pattern;
import net.minecraft.network.chat.Component;

/** Only fixed orders cross the connection. Local settings never become command text. */
final class PanelActions {
    private static final Pattern ENABLED = Pattern.compile("Enabled · ([0-9]{1,4}) left · (.+)");

    private PanelActions() {}

    static boolean allowed(Object original, Object current, PanelState state, boolean memory) {
        return original != null && original == current && state != null && state.host() == memory
                && (memory || !state.entries().isEmpty());
    }

    static boolean canStop(PanelState state) {
        return state != null && (!state.entries().isEmpty() || state.host() && state.preparing());
    }

    static String remoteStop(PanelState state) {
        return canStop(state) && !state.host() ? "minebot stop all" : null;
    }

    static Component modelText(String model) {
        int usage = model.indexOf(" · Used ");
        if (usage >= 0) model = model.substring(0, usage);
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
        return review(endpoint, model, key, limit, null);
    }

    static boolean review(String endpoint, String model, String key, String limit, ModelClient.Settings reuse) {
        try {
            if (reuse == null) ProviderPair.temporary(endpoint, model, key);
            else {
                if (!key.isEmpty() || reuse.revision() == null || !endpoint.equals(reuse.endpoint())) return false;
                ProviderPair.validateTarget(java.net.URI.create(endpoint), model);
            }
            return limit.matches("[1-9][0-9]{0,3}") && Integer.parseInt(limit) <= 1000;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
