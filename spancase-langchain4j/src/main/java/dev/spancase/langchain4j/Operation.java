package dev.spancase.langchain4j;

import java.util.Objects;

/** Stable logical address supplied by the application, scoped to the parent invocation. */
public record Operation(String name, Mode mode, String key, boolean retrying) {
    public enum Mode {
        ONCE,
        KEYED,
        POSITIONAL
    }

    public Operation {
        Objects.requireNonNull(mode);
        if (name == null
                || name.isBlank()
                || (mode == Mode.KEYED) != (key != null)
                || (key != null && key.isBlank()))
            throw new IllegalArgumentException("Invalid operation or occurrence key");
    }

    public static Operation once(String name) {
        return new Operation(name, Mode.ONCE, null, false);
    }

    public static Operation keyed(String name, String key) {
        return new Operation(name, Mode.KEYED, key, false);
    }

    /** Declare that count and order are invariant for this operation. */
    public static Operation positional(String name) {
        return new Operation(name, Mode.POSITIONAL, null, false);
    }

    /** Explicitly retry a failed invocation. Positional retries use the most recent position. */
    public Operation retry() {
        return new Operation(name, mode, key, true);
    }
}
