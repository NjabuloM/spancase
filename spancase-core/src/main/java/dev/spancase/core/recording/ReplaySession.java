package dev.spancase.core.recording;

import static dev.spancase.core.event.ExecutionEvent.Kind.*;

import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.Invocation;
import dev.spancase.core.recording.RequestMatcher.*;
import java.util.*;
import java.util.function.Consumer;

/** One sequential replay. All attempts are checked before the first substitution. */
public final class ReplaySession {
    private final Recording recording;
    private final CapturePolicy policy;
    private final RequestMatcher matcher;
    private final Map<Long, ExecutionEvent> outcomes = new HashMap<>();
    private final List<Diagnostic> warnings = new ArrayList<>();
    private boolean selecting;
    private Diagnostic firstRejection;

    ReplaySession(
            Recording recording,
            CapturePolicy policy,
            DriftPolicy drift,
            Normalization normalization) {
        this.recording = recording;
        this.policy = policy;
        recording.requirePayloads(
                Set.of(MODEL_RESPONSE, MODEL_ERROR, TOOL_CALL, TOOL_RESULT, TOOL_ERROR));
        matcher = new RequestMatcher(recording, policy, drift, normalization);
        // Invocation includes the attempt number. Sibling tool outcomes can be interleaved.
        var openings = new HashMap<Invocation, Long>();
        for (var event : recording.events()) {
            switch (event.kind()) {
                case MODEL_REQUEST, TOOL_CALL -> {
                    if (drift == DriftPolicy.FAIL
                            && event.kind() == MODEL_REQUEST
                            && !RequestInputs.comparable(event))
                        throw new Failure(
                                new Diagnostic(
                                        Code.MODEL_REQUEST_DRIFT_UNAVAILABLE,
                                        recording.scenarioId(),
                                        event.invocation(),
                                        event.sequence(),
                                        null,
                                        event.payload().availability(),
                                        null,
                                        "Incomplete recorded model request"));
                    openings.put(event.invocation(), event.sequence());
                }
                case MODEL_RESPONSE, MODEL_ERROR, TOOL_RESULT, TOOL_ERROR ->
                        outcomes.put(openings.remove(event.invocation()), event);
                case FINAL_OUTPUT -> {
                    /* The application produces its own final output. */
                }
            }
        }
    }

    /** The same filtered snapshot used by the matcher, for adapter-specific preflight. */
    public Recording recording() {
        return recording;
    }

    public CapturePolicy policy() {
        return policy;
    }

    /** Select one outcome, including a recorded error. A failed match consumes nothing. */
    public ExecutionEvent next(ExecutionEvent request) {
        return next(request, ignored -> {});
    }

    /** An adapter can reject a locally incompatible outcome before the attempt is consumed. */
    public ExecutionEvent next(ExecutionEvent request, Consumer<ExecutionEvent> validate) {
        if (selecting) throw new IllegalStateException("Replay selection is already in progress");
        selecting = true;
        try {
            var match = matcher.match(request, sequence -> validate.accept(outcomes.get(sequence)));
            match.warning().ifPresent(warnings::add);
            return outcomes.get(match.recordedSequence());
        } catch (Failure failure) {
            if (firstRejection == null) firstRejection = failure.diagnostic();
            throw failure;
        } finally {
            selecting = false;
        }
    }

    public List<Diagnostic> warnings() {
        return List.copyOf(warnings);
    }

    /** A framework may catch a rejected interaction and subsequently throw a different error. */
    public Optional<Diagnostic> firstRejection() {
        return Optional.ofNullable(firstRejection);
    }

    public List<Diagnostic> unconsumed() {
        return matcher.unconsumed();
    }

    public void verifyComplete() {
        var remaining = unconsumed();
        if (!remaining.isEmpty()) throw new Failure(remaining.getFirst());
    }
}
