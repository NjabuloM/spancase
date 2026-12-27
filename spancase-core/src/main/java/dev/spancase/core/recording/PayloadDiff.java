package dev.spancase.core.recording;

import dev.spancase.core.event.Payload;
import dev.spancase.core.event.Payload.*;
import java.util.*;
import java.util.regex.Pattern;

/** Detect a witnessed difference. Absence of a witness never establishes completeness. */
record PayloadDiff(
        BehaviorDiff.Category category, Set<String> exclusions, boolean sharedSettingsOnly) {
    private static final Pattern CORRELATION =
            Pattern.compile("/requestId|/messages/[0-9]+/(toolCalls/[0-9]+/)?callId");

    boolean changed(Payload left, Payload right) {
        return changed(left, right, "");
    }

    private boolean changed(Payload left, Payload right, String path) {
        if (left instanceof Redacted
                || left instanceof Omitted
                || right instanceof Redacted
                || right instanceof Omitted) return false;
        if (left instanceof Scalar a && right instanceof Scalar b) {
            if (category == BehaviorDiff.Category.OUTPUT_STRUCTURE) return type(a) != type(b);
            return !exclusions.contains(path) && !a.equals(b);
        }
        if (left instanceof ArrayValue a && right instanceof ArrayValue b) {
            if (a.items().size() != b.items().size()) return true;
            for (int i = 0; i < a.items().size(); i++) {
                if (changed(a.items().get(i), b.items().get(i), path + "/" + i)) return true;
            }
            return false;
        }
        if (left instanceof ObjectValue a && right instanceof ObjectValue b) {
            var keys = new HashSet<>(a.fields().keySet());
            keys.addAll(b.fields().keySet());
            for (String key : keys) {
                String child = path + "/" + key;
                var x = a.fields().get(key);
                var y = b.fields().get(key);
                if (category == BehaviorDiff.Category.MODEL_REQUEST_DRIFT
                        && CORRELATION.matcher(child).matches()
                        && correlationLeaf(x)
                        && correlationLeaf(y)) continue;
                // A suppressed map key might be the apparently missing member.
                if (x == null || y == null) {
                    // A newer adapter may expose settings the old profile never captured.
                    if (sharedSettingsOnly && path.isEmpty()) continue;
                    if ((x == null ? a : b).withheld().isEmpty()) return true;
                } else if (changed(x, y, child)) return true;
            }
            return false;
        }
        return true;
    }

    // Privacy filtering can replace an ID with a marker. Never skip a retained container.
    private static boolean correlationLeaf(Payload value) {
        return value == null
                || value instanceof Scalar
                || value instanceof Redacted
                || value instanceof Omitted;
    }

    private static Class<?> type(Scalar value) {
        return value.value() == null ? Void.class : value.value().getClass();
    }
}
