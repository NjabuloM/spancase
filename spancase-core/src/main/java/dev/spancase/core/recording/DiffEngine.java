package dev.spancase.core.recording;

import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.event.Payload.Availability.CAPTURED;
import static dev.spancase.core.recording.BehaviorDiff.Category.*;
import static dev.spancase.core.recording.BehaviorDiff.Reason.*;

import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.ExecutionEvent.*;
import dev.spancase.core.recording.BehaviorDiff.*;
import java.time.Duration;
import java.util.*;

/** Compares two validated, policy-filtered streams. Never consumes a replay session. */
final class DiffEngine {
    private final List<Change> changes = new ArrayList<>();
    private final List<Gap> gaps = new ArrayList<>();
    private final Normalization normalization;

    DiffEngine(Normalization normalization) {
        this.normalization = Objects.requireNonNull(normalization);
    }

    // Intern logical addresses across both streams. Parent numbers are shared, runtime IDs
    // are local. This also avoids recursively traversing deep invocation trees for every key.
    private record Address(
            Integer parent,
            Kind kind,
            String operation,
            String key,
            Integer position,
            String tool) {}

    private record Attempt(int address, int attempt) {}

    private static final class Timeline {
        final Map<Attempt, ExecutionEvent> requests = new LinkedHashMap<>();
        final Map<Attempt, ExecutionEvent> outcomes = new HashMap<>();
        ExecutionEvent output;
        int models;
        int tools;
        Duration elapsed;

        Timeline(List<ExecutionEvent> events, Map<Address, Integer> addresses) {
            var ids = new HashMap<String, Integer>();
            if (events.isEmpty()) return;
            var previous = events.getFirst().timestamp();
            boolean reversed = false;
            for (var event : events) {
                if (event.timestamp().isBefore(previous)) reversed = true;
                previous = event.timestamp();
                var call = event.invocation();
                if (event.kind() == FINAL_OUTPUT) output = event;
                else if (event.outcome() == Outcome.STARTED) {
                    var address =
                            new Address(
                                    ids.get(call.parentId()),
                                    event.kind(),
                                    call.operation(),
                                    call.occurrenceKey(),
                                    call.position(),
                                    event.target() instanceof Tool tool ? tool.name() : null);
                    int id = addresses.computeIfAbsent(address, ignored -> addresses.size());
                    ids.put(call.id(), id);
                    requests.put(new Attempt(id, call.attempt()), event);
                    if (event.kind() == MODEL_REQUEST) models++;
                    else tools++;
                } else {
                    outcomes.put(new Attempt(ids.get(call.id()), call.attempt()), event);
                }
            }
            if (!reversed) elapsed = Duration.between(events.getFirst().timestamp(), previous);
        }
    }

    BehaviorDiff compare(Recording baseline, List<ExecutionEvent> events, Outcome outcome) {
        var addresses = new HashMap<Address, Integer>();
        var before = new Timeline(baseline.events(), addresses);
        var after = new Timeline(events, addresses);
        for (var entry : before.requests.entrySet()) {
            if (!after.requests.containsKey(entry.getKey()))
                change(MISSING_INVOCATION, entry.getValue(), null);
        }
        // Only inversions among common attempts count. Insertions and deletions shift absolute
        // indices.
        long highest = -1;
        for (var entry : after.requests.entrySet()) {
            var attempt = entry.getKey();
            var left = before.requests.get(attempt);
            var right = entry.getValue();
            if (left == null) {
                change(ADDED_INVOCATION, null, right);
                continue;
            }
            if (left.sequence() < highest) change(INVOCATION_ORDER, left, right);
            highest = Math.max(highest, left.sequence());
            if (left.kind() == MODEL_REQUEST) model(left, right);
            else tool(left, right);
            var first = before.outcomes.get(attempt);
            var second = after.outcomes.get(attempt);
            if (first.outcome() != second.outcome())
                changes.add(
                        new Change(
                                EXECUTION_OUTCOME,
                                left.kind(),
                                first.sequence(),
                                second.sequence(),
                                first.outcome().name(),
                                second.outcome().name()));
        }
        if (baseline.outcome() != outcome)
            changes.add(
                    new Change(
                            EXECUTION_OUTCOME,
                            null,
                            null,
                            null,
                            baseline.outcome().name(),
                            outcome.name()));
        output(before.output, after.output);
        budget(MODEL_REQUEST, before.models, after.models);
        budget(TOOL_CALL, before.tools, after.tools);
        if (before.elapsed == null || after.elapsed == null)
            gaps.add(
                    new Gap(
                            EXECUTION_BUDGET,
                            null,
                            null,
                            baseline.events().isEmpty() || events.isEmpty()
                                    ? NO_OBSERVATIONS
                                    : CLOCK_REVERSED,
                            null,
                            null));
        else budget(null, before.elapsed, after.elapsed);
        return new BehaviorDiff(baseline.recordingId(), changes, gaps);
    }

    private void budget(Kind kind, Object before, Object after) {
        if (!before.equals(after))
            changes.add(
                    new Change(
                            EXECUTION_BUDGET,
                            kind,
                            null,
                            null,
                            before.toString(),
                            after.toString()));
    }

    private void output(ExecutionEvent left, ExecutionEvent right) {
        if (left == null && right == null) return;
        if (left == null || right == null) {
            gap(OUTPUT_STRUCTURE, left, right, MISSING_OUTPUT);
            return;
        }
        payload(OUTPUT_STRUCTURE, left, right, Set.of(), false);
    }

    private void model(ExecutionEvent left, ExecutionEvent right) {
        var a = (Model) left.target();
        var b = (Model) right.target();
        boolean metadataChanged = false;
        if (a.unresolved() || b.unresolved())
            gap(MODEL_REQUEST_DRIFT, left, right, UNRESOLVED_MODEL);
        else {
            boolean withheld = a.metadataWithheld() || b.metadataWithheld();
            if (withheld) gap(MODEL_REQUEST_DRIFT, left, right, MODEL_METADATA_WITHHELD);
            if (different(a.inputProfile(), b.inputProfile(), withheld)) {
                gap(MODEL_REQUEST_DRIFT, left, right, DIFFERENT_INPUT_PROFILE);
            }
            metadataChanged =
                    different(a.provider(), b.provider(), withheld)
                            || different(a.name(), b.name(), withheld);
        }
        payload(MODEL_REQUEST_DRIFT, left, right, normalization.modelPaths(), metadataChanged);
    }

    private static boolean different(String a, String b, boolean withheld) {
        return (!withheld || (a != null && b != null)) && !Objects.equals(a, b);
    }

    private static boolean compatibleProfiles(Model a, Model b) {
        if (!Objects.equals(a.inputProfile(), b.inputProfile())) return false;
        // Two absent profiles establish legacy coverage only if neither could have been masked.
        return a.inputProfile() != null || (!a.metadataWithheld() && !b.metadataWithheld());
    }

    private void tool(ExecutionEvent left, ExecutionEvent right) {
        var name = ((Tool) left.target()).name();
        payload(
                ARGUMENT_DRIFT,
                left,
                right,
                normalization.toolPaths().getOrDefault(name, Set.of()),
                false);
    }

    private void payload(
            Category category,
            ExecutionEvent left,
            ExecutionEvent right,
            Set<String> paths,
            boolean metadataChanged) {
        if (left.payload().availability() != CAPTURED || right.payload().availability() != CAPTURED)
            gap(category, left, right, INCOMPLETE_PAYLOAD);
        boolean sharedSettingsOnly =
                left.target() instanceof Model a
                        && right.target() instanceof Model b
                        && !compatibleProfiles(a, b);
        if (metadataChanged
                || new PayloadDiff(category, paths, sharedSettingsOnly)
                        .changed(left.payload(), right.payload())) change(category, left, right);
    }

    private void change(Category category, ExecutionEvent left, ExecutionEvent right) {
        changes.add(
                new Change(
                        category,
                        (left == null ? right : left).kind(),
                        left == null ? null : left.sequence(),
                        right == null ? null : right.sequence(),
                        null,
                        null));
    }

    private void gap(Category category, ExecutionEvent left, ExecutionEvent right, Reason reason) {
        gaps.add(
                new Gap(
                        category,
                        left == null ? null : left.sequence(),
                        right == null ? null : right.sequence(),
                        reason,
                        left == null ? null : left.payload().availability(),
                        right == null ? null : right.payload().availability()));
    }
}
