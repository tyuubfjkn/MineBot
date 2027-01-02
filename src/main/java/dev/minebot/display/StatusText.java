package dev.minebot.display;

import dev.minebot.survival.Needs.Notice;
import dev.minebot.survival.Vitals;
import dev.minebot.task.Outcome;
import dev.minebot.task.TaskSlot;

/** Public labels use a closed vocabulary. Owner-only details can include the stop reason. */
public record StatusText(String vitals, String activity, boolean urgent) {
    static StatusText render(Vitals values, Outcome task, int total, String alert) {
        String health = health(values) + " · Food " + values.food() + "/20";
        if ("PLAYER_DANGER".equals(alert)) return new StatusText(health, "Player danger", true);
        if ("SELF_DANGER".equals(alert)) return new StatusText(health, "In danger", true);
        if (values.lowHealth()) return new StatusText(health, "Low HP", true);
        return new StatusText(health, action(task, total), false);
    }

    public static String health(Vitals values) {
        return "HP " + points(values.health()) + "/" + points(values.maximum());
    }

    private static String points(float value) {
        if (value > 0 && value < 0.1F) return "<0.1";
        int tenths = Math.round(value * 10);
        return tenths % 10 == 0 ? Integer.toString(tenths / 10) : tenths / 10 + "." + tenths % 10;
    }

    StatusText supplies(Notice notice) {
        if (urgent) return activity.equals("Low HP") && notice == Notice.FOOD
                ? new StatusText(vitals, "Low HP · Need food", true) : this;
        return new StatusText(vitals, switch (notice) {
            case READY -> "Ready";
            case FOOD -> "Need food";
            case SUPPLIES -> "Need supplies";
            case TOOL -> "Low durability";
            case SPACE -> "Inventory full";
            case NONE -> activity;
        }, false);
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
                case "deliver" -> total > 0 ? "Delivering " + task.completed() + "/" + total : "Delivering";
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
        var task = slot.outcome();
        var text = render(values, task, total(slot), alert);
        String label = action(task, total(slot));
        if (slot.pause().isPresent()) {
            label = slot.pause().orElseThrow().gaps().isEmpty() ? "Ready" : "Paused for supplies";
        } else if (!task.reason().isBlank() && !label.equalsIgnoreCase(task.reason())
                && (task.state() == Outcome.State.CANCELLED || task.state() == Outcome.State.FAILED
                || task.state() == Outcome.State.BLOCKED)) {
            label = task.reason();
        }
        if (task.state() != Outcome.State.RUNNING && !slot.plan().isEmpty()) {
            var step = slot.plan().getFirst();
            label += " · " + action(new Outcome(Outcome.State.RUNNING, step.action(), task.completed()), total(slot));
        }
        return text.vitals() + (text.urgent() ? " · " + text.activity() : "")
                + " · " + label + (slot.pending().isPresent() ? " · Request pending" : "");
    }
}
