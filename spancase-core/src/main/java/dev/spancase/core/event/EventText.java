package dev.spancase.core.event;

final class EventText {
    private EventText() {}

    static void label(String value) {
        if (value == null
                || value.isBlank()
                || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Expected a non-blank event label");
        }
        unicode(value);
    }

    static void unicode(String value) {
        if (value.codePoints()
                .anyMatch(c -> c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE)) {
            throw new IllegalArgumentException("Invalid Unicode in event");
        }
    }
}
