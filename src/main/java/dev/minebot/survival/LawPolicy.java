package dev.minebot.survival;

import dev.minebot.task.Step;
import dev.minebot.world.Observation;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;

/** Server policy. Plan verbs are distinct from internal, one-input permissions. */
public final class LawPolicy {
    public static final String NO_COMBAT = "I cannot attack players or creatures.";
    private static final Set<String> ORDERS = Set.of("follow", "return", "return_to_owner", "retreat",
            "mine_iron", "bridge", "deliver");

    private LawPolicy() {}

    public static boolean order(Step action) {
        if (action == null || action.action() == null) return false;
        if (action.action().equals("hold")) return "self".equals(action.target()) && action.count() >= 1 && action.count() <= 10;
        return ORDERS.contains(action.action());
    }

    public record Decision(boolean allowed, String reason, Set<UUID> warn, Optional<BlockPos> landing) {}

    /** The caller supplies a live observation for this exact action, never a cached route. */
    public static Decision decide(Observation view, Step action, boolean authorized, boolean stopped) {
        var risk = view.risk();
        if (!risk.warning().isEmpty() || !risk.threatened().isEmpty())
            return new Decision(false, risk.warning(), risk.threatened(), Optional.empty());
        if (!authorized || stopped) return deny(stopped ? "stopped" : "not authorized");
        return switch (action.action()) {
            case "escape" -> risk.landing() == null ? deny("no safe step")
                    : new Decision(true, "", Set.of(), Optional.of(risk.landing()));
            case "aim", "move", "place", "break" -> new Decision(true, "", Set.of(), Optional.empty());
            case "attack" -> deny(NO_COMBAT);
            default -> order(action) ? new Decision(true, "", Set.of(), Optional.empty()) : deny("unsupported action");
        };
    }

    private static Decision deny(String reason) {
        return new Decision(false, reason, Set.of(), Optional.empty());
    }
}
