package dev.spancase.core.event;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * One observation at the adapter boundary. IDs and sequence are assigned once by the recorder.
 * Provenance describes the source of the interaction, independently of contract evaluation.
 */
public record ExecutionEvent(
        String scenarioId,
        String executionId,
        String eventId,
        long sequence,
        Invocation invocation,
        Kind kind,
        Provenance provenance,
        Target target,
        Instant timestamp,
        Duration duration,
        Trace trace,
        Payload payload) {

    public enum Provenance {
        LIVE,
        RECORDED,
        STUBBED
    }

    public enum Outcome {
        STARTED,
        SUCCEEDED,
        FAILED
    }

    public enum Kind {
        MODEL_REQUEST(Outcome.STARTED),
        MODEL_RESPONSE(Outcome.SUCCEEDED),
        MODEL_ERROR(Outcome.FAILED),
        TOOL_CALL(Outcome.STARTED),
        TOOL_RESULT(Outcome.SUCCEEDED),
        TOOL_ERROR(Outcome.FAILED),
        FINAL_OUTPUT(Outcome.SUCCEEDED);

        private final Outcome outcome;

        Kind(Outcome outcome) {
            this.outcome = outcome;
        }
    }

    public sealed interface Target permits Model, Tool {
        /** Return the target to retain for the group, or empty if the retry conflicts. */
        default Optional<Target> retryTarget(Target next) {
            if (equals(next)) return Optional.of(this);
            if (this instanceof Model established && next instanceof Model attempt) {
                if (established.unresolved()) return Optional.of(attempt);
                if (attempt.unresolved()) return Optional.of(established);
            }
            return Optional.empty();
        }
    }

    /** Withheld metadata prevents comparison even when all retained labels happen to match. */
    public record Model(String provider, String name, String inputProfile, boolean metadataWithheld)
            implements Target {
        public Model(String provider, String name) {
            this(provider, name, null);
        }

        public Model(String provider, String name, String inputProfile) {
            this(provider, name, inputProfile, false);
        }

        public Model {
            if (provider != null) EventText.label(provider);
            if (name != null) EventText.label(name);
            if (inputProfile != null) EventText.label(inputProfile);
        }

        /** Setup failed before resolving the model. Privacy-filtered targets remain resolved. */
        public boolean unresolved() {
            return !metadataWithheld && provider == null && name == null && inputProfile == null;
        }
    }

    public record Tool(String name) implements Target {
        public Tool {
            EventText.label(name);
        }
    }

    /** Optional correlation with a distributed trace. A span ID may be unavailable. */
    public record Trace(String traceId, String spanId) {
        public Trace {
            EventText.label(traceId);
            if (spanId != null) EventText.label(spanId);
        }
    }

    public ExecutionEvent {
        EventText.label(scenarioId);
        EventText.label(executionId);
        EventText.label(eventId);
        Objects.requireNonNull(invocation);
        Objects.requireNonNull(provenance);
        Objects.requireNonNull(timestamp);
        Objects.requireNonNull(payload);
        if (sequence < 0 || (duration != null && duration.isNegative())) {
            throw new IllegalArgumentException("Negative event sequence or duration");
        }
        boolean validTarget =
                switch (kind) {
                    case MODEL_REQUEST, MODEL_RESPONSE, MODEL_ERROR -> target instanceof Model;
                    case TOOL_CALL, TOOL_RESULT, TOOL_ERROR -> target instanceof Tool;
                    case FINAL_OUTPUT -> target == null;
                };
        if (!validTarget) {
            throw new IllegalArgumentException("Target does not match event kind");
        }
        if (target instanceof Tool && invocation.parentId() == null) {
            throw new IllegalArgumentException("Tool events require a parent model invocation");
        }
    }

    public Outcome outcome() {
        return kind.outcome;
    }

    @Override
    public String toString() {
        return "ExecutionEvent[sequence="
                + sequence
                + ", kind="
                + kind
                + ", provenance="
                + provenance
                + "]";
    }
}
