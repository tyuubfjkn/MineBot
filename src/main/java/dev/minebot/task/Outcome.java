package dev.minebot.task;

public record Outcome(State state, String reason, int completed) {
    public enum State {
        IDLE, PENDING, RUNNING, AWAIT_CONFIRM, BLOCKED, DONE, CANCELLED, FAILED
    }
}
