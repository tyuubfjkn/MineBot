package dev.minebot.display;

import dev.minebot.survival.Vitals;
import dev.minebot.task.Outcome;
import dev.minebot.task.TaskSlot;

/** All labels are from a closed vocabulary. No plan targets, player input or stop reasons. */
public record StatusText(String vitals, String activity, boolean urgent) {
    static StatusText render(Vitals values, Outcome task, int total, String alert) {
        String health = "HP " + points(values.health()) + "/" + points(values.maximum())
                + " · Food " + values.food() + "/20";
        if ("PLAYER_DANGER".equals(alert)) return new StatusText(health, "Player danger", true);
        if ("SELF_DANGER".equals(alert)) return new StatusText(health, "In danger", true);
        if (values.lowHealth()) return new StatusText(health, "Low HP", true);
        return new StatusText(health, action(task, total), false);
    }

    private static String points(float value) {
        return value == (int) value ? Integer.toString((int) value) : Float.toString(value);
    }

    static int total(TaskSlot slot) {
        return slot.plan().isEmpty() ? 0 : slot.plan().getFirst().count();
    }

    private static String action(Outcome task, int total) {
        return switch (task.state()) {
            case IDLE -> "waiting".equals(task.reason()) ? "Waiting" : "Idle";
            case PENDING -> "Thinking";
            case RUNNING -> switch (task.reason()) {
                case "follow" -> "Following";
                case "return", "return_to_owner" -> "Returning";
                case "retreat" -> "Retreating";
                case "deliver" -> "Delivering";
                case "mine_iron" -> "Mining iron " + task.completed() + "/" + total;
                case "bridge" -> "Bridge " + task.completed() + "/" + total;
                default -> "Working";
            };
            case AWAIT_CONFIRM -> "Awaiting confirmation";
            case BLOCKED -> "Blocked";
            case DONE -> "Done";
            case CANCELLED -> "Stopped";
            case FAILED -> "Failed";
        };
    }

    public static String details(TaskSlot slot, Vitals values, String alert) {
        var text = render(values, slot.outcome(), total(slot), alert);
        return text.vitals() + (text.urgent() ? " · " + text.activity() : "")
                + " · " + action(slot.outcome(), total(slot));
    }
}
