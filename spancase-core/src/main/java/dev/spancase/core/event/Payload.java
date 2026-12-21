package dev.spancase.core.event;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable evidence after capture selection and redaction. Only permitted field names and safe
 * reason codes belong here. Containers derive their availability from the retained structure.
 */
public sealed interface Payload {
    enum Availability {
        CAPTURED,
        OMITTED,
        REDACTED,
        PARTIAL
    }

    Availability availability();

    /** JSON null is captured by constructing a scalar with a null value. */
    record Scalar(Object value) implements Payload {
        public Scalar {
            value =
                    switch (value) {
                        case null -> null;
                        case String text -> {
                            EventText.unicode(text);
                            yield text;
                        }
                        case Boolean flag -> flag;
                        case BigDecimal decimal -> decimal.stripTrailingZeros();
                        case BigInteger integer -> new BigDecimal(integer).stripTrailingZeros();
                        case Byte b -> decimal(b);
                        case Short s -> decimal(s);
                        case Integer i -> decimal(i);
                        case Long l -> decimal(l);
                        default ->
                                throw new IllegalArgumentException(
                                        "Expected a JSON scalar with exact numeric precision");
                    };
        }

        private static BigDecimal decimal(long value) {
            return BigDecimal.valueOf(value).stripTrailingZeros();
        }

        @Override
        public Availability availability() {
            return Availability.CAPTURED;
        }

        @Override
        public String toString() {
            return "Scalar[CAPTURED]";
        }
    }

    /** Suppressed entries contribute only safe rule IDs. Their keys are never stored. */
    record ObjectValue(Map<String, Payload> fields, Set<String> withheld) implements Payload {
        public ObjectValue {
            fields = Map.copyOf(fields);
            fields.keySet().forEach(EventText::unicode);
            withheld = Set.copyOf(withheld);
            withheld.forEach(EventText::label);
        }

        @Override
        public Availability availability() {
            return withheld.isEmpty() ? aggregate(fields.values()) : Availability.PARTIAL;
        }

        @Override
        public String toString() {
            return "ObjectValue[" + availability() + "]";
        }
    }

    /** Withheld elements retain their original positions. */
    record ArrayValue(List<Payload> items) implements Payload {
        public ArrayValue {
            items = List.copyOf(items);
        }

        @Override
        public Availability availability() {
            return aggregate(items);
        }

        @Override
        public String toString() {
            return "ArrayValue[" + availability() + "]";
        }
    }

    record Omitted(String reason) implements Payload {
        public Omitted {
            EventText.label(reason);
        }

        @Override
        public Availability availability() {
            return Availability.OMITTED;
        }
    }

    record Redacted(String ruleId) implements Payload {
        public Redacted {
            EventText.label(ruleId);
        }

        @Override
        public Availability availability() {
            return Availability.REDACTED;
        }
    }

    private static Availability aggregate(Iterable<Payload> children) {
        for (Payload child : children) {
            if (child.availability() != Availability.CAPTURED) {
                return Availability.PARTIAL;
            }
        }
        return Availability.CAPTURED;
    }
}
