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
    private final InteractionPlan plan;
    private final Map<Long, ExecutionEvent> outcomes = new HashMap<>();
    private final List<Diagnostic> warnings = new ArrayList<>();
    private boolean selecting;
    private Diagnostic firstRejection;

    ReplaySession(
            Recording recording,
            CapturePolicy policy,
            DriftPolicy drift,
            Normalization normalization) {
        this(
                recording,
                policy,
                drift,
                normalization,
                InteractionPlan.fixture(
                        recording.recordingId(),
                        InteractionPlan.Model.RECORDED,
                        InteractionPlan.Tool.RECORDED));
    }

    ReplaySession(
            Recording recording,
            CapturePolicy policy,
            DriftPolicy drift,
            Normalization normalization,
            InteractionPlan plan) {
        this.plan = plan;
        this.recording = recording;
        this.policy = policy;
        var required = EnumSet.of(MODEL_RESPONSE, MODEL_ERROR, TOOL_CALL, TOOL_RESULT, TOOL_ERROR);
        required.removeIf(kind -> !plan.replays(kind));
        recording.requirePayloads(required);
        matcher = new RequestMatcher(recording, policy, drift, normalization);
        // Invocation includes the attempt number. Sibling tool outcomes can be interleaved.
        var openings = new HashMap<Invocation, Long>();
        for (var event : recording.events()) {
            if (!plan.replays(event.kind())) continue;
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

    public InteractionPlan plan() {
        return plan;
    }

    /**
     * Bind an observed live parent by logical address without replaying its attempts or payload.
     */
    public void bindLiveModel(ExecutionEvent request) {
        if (selecting
                || plan.replays(MODEL_REQUEST)
                || request.kind() != MODEL_REQUEST
                || request.provenance() != ExecutionEvent.Provenance.LIVE)
            throw new IllegalStateException("Expected a live model request for recorded tools");
        matcher.bindLiveModel(request);
    }

    /** Select one outcome, including a recorded error. A failed match consumes nothing. */
    public ExecutionEvent next(ExecutionEvent request) {
        return next(request, ignored -> {});
    }

    /** An adapter can reject a locally incompatible outcome before the attempt is consumed. */
    public ExecutionEvent next(ExecutionEvent request, Consumer<ExecutionEvent> validate) {
        if (!plan.replays(request.kind()))
            throw new IllegalStateException("This boundary is not configured for replay");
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
        return matcher.unconsumed(plan::replays);
    }

    public void verifyComplete() {
        var remaining = unconsumed();
        if (!remaining.isEmpty()) throw new Failure(remaining.getFirst());
    }
}
