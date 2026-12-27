package dev.spancase.core.recording;

import dev.spancase.core.event.ExecutionEvent.Kind;
import dev.spancase.core.event.Payload.Availability;
import java.util.List;

/** Read-only comparison against one approved recording. No payload values or field names. */
public record BehaviorDiff(String baselineId, List<Change> changes, List<Gap> unavailable) {
    public BehaviorDiff {
        changes = List.copyOf(changes);
        unavailable = List.copyOf(unavailable);
    }

    public enum Category {
        ADDED_INVOCATION,
        MISSING_INVOCATION,
        INVOCATION_ORDER,
        ARGUMENT_DRIFT,
        MODEL_REQUEST_DRIFT,
        OUTPUT_STRUCTURE,
        EXECUTION_BUDGET,
        EXECUTION_OUTCOME
    }

    public enum Reason {
        INCOMPLETE_PAYLOAD,
        MODEL_METADATA_WITHHELD,
        UNRESOLVED_MODEL,
        DIFFERENT_INPUT_PROFILE,
        MISSING_OUTPUT,
        NO_OBSERVATIONS,
        CLOCK_REVERSED
    }

    /**
     * Sequences identify the affected observations. Run-wide changes have no sequence. Only counts,
     * elapsed durations and outcomes carry before and after values.
     */
    public record Change(
            Category category,
            Kind kind,
            Long baselineSequence,
            Long currentSequence,
            String before,
            String after) {}

    /** A comparison can have both a change and an evidence gap for the same event pair. */
    public record Gap(
            Category category,
            Long baselineSequence,
            Long currentSequence,
            Reason reason,
            Availability baselineAvailability,
            Availability currentAvailability) {}
}
