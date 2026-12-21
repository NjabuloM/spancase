package dev.spancase.core.event;

/**
 * Adapter-assigned logical identity. A null parent denotes the scenario root. Use an occurrence key
 * for semantic repetitions or a zero-based position for explicitly positional repetitions. Attempts
 * start at zero and reuse the same logical ID only for explicit retry groups.
 */
public record Invocation(
        String id,
        String parentId,
        String operation,
        String occurrenceKey,
        Integer position,
        int attempt) {

    public Invocation {
        EventText.label(id);
        EventText.label(operation);
        if (parentId != null) {
            EventText.label(parentId);
            if (id.equals(parentId)) {
                throw new IllegalArgumentException("An invocation cannot be its own parent");
            }
        }
        if (occurrenceKey != null) {
            EventText.label(occurrenceKey);
        }
        if (position != null && (position < 0 || occurrenceKey != null)) {
            throw new IllegalArgumentException(
                    "Expected either a stable occurrence key or a non-negative position");
        }
        if (attempt < 0) {
            throw new IllegalArgumentException("Negative attempt index");
        }
    }
}
