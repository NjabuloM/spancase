package dev.spancase.core.recording;

import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.event.Payload.Availability.CAPTURED;
import static dev.spancase.core.recording.RequestMatcher.Code.*;

import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.ExecutionEvent.Model;
import dev.spancase.core.event.ExecutionEvent.Tool;
import dev.spancase.core.event.Invocation;
import dev.spancase.core.event.Payload.Availability;
import java.util.*;
import java.util.function.LongConsumer;
import java.util.function.Predicate;

/**
 * One sequential execution against a validated recording. Feed opening events in the order they
 * occur. A rejected request never advances the matcher or selects an alternative.
 */
public final class RequestMatcher {
    public enum DriftPolicy {
        IGNORE,
        WARN,
        FAIL
    }

    public enum Comparison {
        EQUAL,
        SKIPPED,
        DIFFERENT,
        UNAVAILABLE
    }

    public enum Code {
        MODEL_REQUEST_DRIFT,
        MODEL_REQUEST_DRIFT_UNAVAILABLE,
        RECORDING_PAYLOAD_UNAVAILABLE,
        REPLAY_TOOL_MISMATCH,
        REPLAY_UNMATCHED_INTERACTION,
        REPLAY_UNMATCHED_ATTEMPT,
        REPLAY_UNCONSUMED_INTERACTION,
        REPLAY_UNCONSUMED_ATTEMPT,
        REPLAY_DUPLICATE_CONSUMPTION
    }

    /**
     * Labels have passed the current policy. Values, hashes and dynamic field names are excluded.
     */
    public record Diagnostic(
            Code code,
            String scenario,
            Invocation invocation,
            Long recordedSequence,
            Long incomingSequence,
            Availability recordedAvailability,
            Availability incomingAvailability,
            String reason) {}

    public record Match(
            long recordedSequence, Comparison comparison, Optional<Diagnostic> warning) {}

    public static final class Failure extends IllegalStateException {
        private final Diagnostic diagnostic;

        Failure(Diagnostic diagnostic) {
            super(diagnostic.toString());
            this.diagnostic = diagnostic;
        }

        public Diagnostic diagnostic() {
            return diagnostic;
        }

        public Code code() {
            return diagnostic.code();
        }
    }

    // Parent IDs below are always in the recording's namespace. Resolve the incoming parent
    // through an earlier successful match, never by comparing IDs from different executions.
    private record Address(String parent, String operation, String key, Integer position) {
        Address(String parent, Invocation invocation) {
            this(parent, invocation.operation(), invocation.occurrenceKey(), invocation.position());
        }
    }

    private static final class Group {
        final List<ExecutionEvent> attempts = new ArrayList<>();
        int next;
        String liveParentId;

        String id() {
            return attempts.getFirst().invocation().id();
        }
    }

    private final Recording recording;
    private final CapturePolicy policy;
    private final DriftPolicy drift;
    private final Normalization normalization;
    private final Map<Address, Group> requests = new LinkedHashMap<>();
    private final Map<String, Group> bindings = new HashMap<>();
    private String executionId;

    // Only RecordingStore constructs a matcher. Its load has already applied the same read
    // policy to the baseline, validated addresses and discarded incompatible cached hashes.
    RequestMatcher(
            Recording recording,
            CapturePolicy policy,
            DriftPolicy drift,
            Normalization normalization) {
        this.recording = recording;
        this.policy = policy;
        this.drift = Objects.requireNonNull(drift);
        this.normalization = Objects.requireNonNull(normalization);
        for (var event : recording.events()) {
            if (event.kind() != MODEL_REQUEST && event.kind() != TOOL_CALL) continue;
            var invocation = event.invocation();
            var address = new Address(invocation.parentId(), invocation);
            requests.computeIfAbsent(address, ignored -> new Group()).attempts.add(event);
        }
    }

    public Match match(ExecutionEvent request) {
        return match(request, ignored -> {});
    }

    // A live turn may have no counterpart. Only a tool under an unmatched turn must fail.
    void bindLiveModel(ExecutionEvent request) {
        if (!recording.scenarioId().equals(request.scenarioId())
                || (executionId != null && !executionId.equals(request.executionId())))
            throw new IllegalArgumentException("Scenario or execution changed");
        var invocation = request.invocation();
        if (invocation.parentId() != null)
            throw new IllegalArgumentException("Expected a root model turn");
        var group = requests.get(new Address(null, invocation));
        var previous = bindings.get(invocation.id());
        if (previous != null && previous != group)
            throw new IllegalStateException("Live model binding changed");
        executionId = request.executionId();
        if (group == null) return;
        if (group.liveParentId != null && !group.liveParentId.equals(invocation.id()))
            throw new IllegalStateException("Duplicate live parent at one logical address");
        group.liveParentId = invocation.id();
        bindings.put(invocation.id(), group);
    }

    Match match(ExecutionEvent request, LongConsumer beforeConsume) {
        if (request.kind() != MODEL_REQUEST && request.kind() != TOOL_CALL)
            throw new IllegalArgumentException("Expected MODEL_REQUEST or TOOL_CALL");
        var incoming =
                policy.apply(
                        request,
                        false,
                        new RecordingException.Context(
                                recording.scenarioId(), recording.recordingId(), 0));
        var group = select(incoming);
        var expected = group.attempts.get(group.next);
        var match =
                incoming.kind() == TOOL_CALL ? tool(expected, incoming) : model(expected, incoming);
        beforeConsume.accept(expected.sequence());
        executionId = incoming.executionId();
        bindings.put(incoming.invocation().id(), group);
        group.next++;
        return match;
    }

    /** Report skipped groups once and each outstanding retry of a partially matched group. */
    public List<Diagnostic> unconsumed() {
        return unconsumed(kind -> true);
    }

    List<Diagnostic> unconsumed(Predicate<ExecutionEvent.Kind> selected) {
        var remaining = new ArrayList<Diagnostic>();
        for (var group : requests.values()) {
            if (!selected.test(group.attempts.getFirst().kind())) continue;
            for (int i = group.next; i < group.attempts.size(); i++) {
                var event = group.attempts.get(i);
                remaining.add(
                        new Diagnostic(
                                i == 0 ? REPLAY_UNCONSUMED_INTERACTION : REPLAY_UNCONSUMED_ATTEMPT,
                                recording.scenarioId(),
                                event.invocation(),
                                event.sequence(),
                                null,
                                event.payload().availability(),
                                null,
                                i == 0 ? "Interaction was skipped" : "Retry was skipped"));
                if (i == 0) break;
            }
        }
        return List.copyOf(remaining);
    }

    private Group select(ExecutionEvent incoming) {
        var invocation = incoming.invocation();
        if (!recording.scenarioId().equals(incoming.scenarioId())
                || (executionId != null && !executionId.equals(incoming.executionId())))
            throw failure(
                    REPLAY_UNMATCHED_INTERACTION, null, incoming, "Scenario or execution changed");
        var parent = bindings.get(invocation.parentId());
        if (invocation.parentId() != null && parent == null)
            throw failure(REPLAY_UNMATCHED_INTERACTION, null, incoming, "Parent has not matched");
        if (incoming.kind() == TOOL_CALL
                && parent.liveParentId == null
                && parent.next != parent.attempts.size())
            throw failure(
                    REPLAY_UNMATCHED_ATTEMPT, null, incoming, "Parent retry group is incomplete");
        var address = new Address(parent == null ? null : parent.id(), invocation);
        var group = requests.get(address);
        if (group == null || group.attempts.getFirst().kind() != incoming.kind())
            throw failure(
                    REPLAY_UNMATCHED_INTERACTION, null, incoming, "No request at this address");
        var first = group.attempts.getFirst();
        if (address.position() != null && address.position() > 0) {
            var previous =
                    requests.get(
                            new Address(
                                    address.parent(),
                                    address.operation(),
                                    null,
                                    address.position() - 1));
            if (previous == null || previous.next == 0)
                throw failure(
                        REPLAY_UNMATCHED_INTERACTION,
                        first,
                        incoming,
                        "Position skipped an earlier occurrence");
        }
        if (invocation.attempt() < group.next)
            throw failure(
                    REPLAY_DUPLICATE_CONSUMPTION,
                    group.attempts.get(invocation.attempt()),
                    incoming,
                    "Attempt already matched");
        if (invocation.attempt() != group.next || group.next >= group.attempts.size())
            throw failure(
                    REPLAY_UNMATCHED_ATTEMPT, first, incoming, "Missing or out-of-order attempt");
        var bound = bindings.get(invocation.id());
        if (group.next == 0 ? bound != null : bound != group)
            throw failure(
                    REPLAY_UNMATCHED_INTERACTION, first, incoming, "Invocation binding changed");
        return group;
    }

    private Match model(ExecutionEvent expected, ExecutionEvent incoming) {
        if (drift == DriftPolicy.IGNORE)
            return new Match(expected.sequence(), Comparison.SKIPPED, Optional.empty());
        var left = (Model) expected.target();
        var right = (Model) incoming.target();
        if (!RequestInputs.comparable(expected) || !RequestInputs.comparable(incoming))
            return drift(
                    expected,
                    incoming,
                    MODEL_REQUEST_DRIFT_UNAVAILABLE,
                    left.metadataWithheld() || right.metadataWithheld()
                            ? "Model metadata withheld"
                            : "Incomplete request evidence");
        if (!Objects.equals(left.inputProfile(), right.inputProfile()))
            return drift(
                    expected,
                    incoming,
                    MODEL_REQUEST_DRIFT_UNAVAILABLE,
                    "Different input coverage");
        var paths = normalization.modelPaths();
        String recorded =
                paths.isEmpty() ? recording.requestFingerprints().get(expected.sequence()) : null;
        if (recorded == null) recorded = RequestInputs.fingerprint(expected, paths);
        if (!recorded.equals(RequestInputs.fingerprint(incoming, paths)))
            return drift(
                    expected, incoming, MODEL_REQUEST_DRIFT, "Canonical model requests differ");
        return equal(expected);
    }

    private Match drift(
            ExecutionEvent expected, ExecutionEvent incoming, Code code, String reason) {
        var diagnostic = diagnostic(code, expected, incoming, reason);
        if (drift == DriftPolicy.FAIL) throw new Failure(diagnostic);
        return new Match(
                expected.sequence(),
                code == MODEL_REQUEST_DRIFT ? Comparison.DIFFERENT : Comparison.UNAVAILABLE,
                Optional.of(diagnostic));
    }

    private Match tool(ExecutionEvent expected, ExecutionEvent incoming) {
        if (expected.payload().availability() != CAPTURED
                || incoming.payload().availability() != CAPTURED)
            throw failure(
                    RECORDING_PAYLOAD_UNAVAILABLE,
                    expected,
                    incoming,
                    "Complete tool arguments required");
        var name = ((Tool) expected.target()).name();
        if (!name.equals(((Tool) incoming.target()).name()))
            throw failure(REPLAY_TOOL_MISMATCH, expected, incoming, "Tool names differ");
        var paths = normalization.toolPaths().getOrDefault(name, Set.of());
        if (!RequestInputs.canonical(expected.payload(), paths)
                .equals(RequestInputs.canonical(incoming.payload(), paths)))
            throw failure(REPLAY_TOOL_MISMATCH, expected, incoming, "Canonical arguments differ");
        return equal(expected);
    }

    private static Match equal(ExecutionEvent event) {
        return new Match(event.sequence(), Comparison.EQUAL, Optional.empty());
    }

    private static Failure failure(
            Code code, ExecutionEvent expected, ExecutionEvent incoming, String reason) {
        return new Failure(diagnostic(code, expected, incoming, reason));
    }

    private static Diagnostic diagnostic(
            Code code, ExecutionEvent expected, ExecutionEvent incoming, String reason) {
        return new Diagnostic(
                code,
                incoming.scenarioId(),
                incoming.invocation(),
                expected == null ? null : expected.sequence(),
                incoming.sequence(),
                expected == null ? null : expected.payload().availability(),
                incoming.payload().availability(),
                reason);
    }
}
