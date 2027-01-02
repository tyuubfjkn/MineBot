package dev.minebot.task;

public record Step(String action, String target, int count) {
    /** Each of these can track a live owner in survival. Delivery has its own checks. */
    boolean approachesOwner() {
        return "follow".equals(action) || returnsToOwner();
    }

    boolean returnsToOwner() {
        return "retreat".equals(action) || "return".equals(action) || "return_to_owner".equals(action);
    }
}
