package dev.minebot.model;

/** Simulate the transport's retryable failure without opening a connection. */
public final class RetryFixture {
    private RetryFixture() {}

    public static RuntimeException disconnected() {
        return new ModelClient.Failure(ModelClient.Kind.CONNECTION);
    }

    public static RuntimeException busy() {
        return new ModelClient.Failure(ModelClient.Kind.BUSY);
    }
}
