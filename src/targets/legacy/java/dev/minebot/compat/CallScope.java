package dev.minebot.compat;

import java.util.NoSuchElementException;
import java.util.function.Supplier;

/**
 * Only the synchronous ScopedValue operations MineBot needs on Java 21.
 * Legacy package-local names take precedence over java.lang's preview type,
 * so the same guarded callbacks use the JDK implementation on 26.x.
 */
public abstract class CallScope<T> {
    // Keep scopes independent and never pass a packet or action permit to a child thread.
    private final ThreadLocal<Binding> current = new ThreadLocal<>();

    public static <T> CallScope<T>.Binding where(CallScope<T> key, T value) {
        return key.new Binding(value);
    }

    public final boolean isBound() {
        return current.get() != null;
    }

    public final T get() {
        var binding = current.get();
        if (binding == null) throw new NoSuchElementException();
        return binding.value;
    }

    public final class Binding {
        private final T value;

        private Binding(T value) {
            this.value = value;
        }

        public void run(Runnable action) {
            call(() -> {
                action.run();
                return null;
            });
        }

        public <R> R call(Supplier<R> action) {
            var previous = current.get();
            current.set(this);
            try {
                return action.get();
            } finally {
                if (previous == null) current.remove();
                else current.set(previous);
            }
        }
    }
}
