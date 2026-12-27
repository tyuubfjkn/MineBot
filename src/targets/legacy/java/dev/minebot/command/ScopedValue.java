package dev.minebot.command;

import dev.minebot.compat.CallScope;

/** Resolve shared code to CallScope without enabling Java 21 preview APIs. */
final class ScopedValue<T> extends CallScope<T> {
    static <T> ScopedValue<T> newInstance() {
        return new ScopedValue<>();
    }
}
