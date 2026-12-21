package dev.spancase.core.recording;

import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.event.ExecutionEvent.Outcome.SUCCEEDED;
import static dev.spancase.core.recording.RecordingException.Code.RECORDING_INVALID;
import static dev.spancase.core.recording.RecordingStore.Storage.INLINE;
import static dev.spancase.core.recording.RecordingStoreTest.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.Invocation;
import dev.spancase.core.event.Payload.Scalar;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EventSequenceTest {
    @TempDir Path root;

    @Test
    void modelErrorsAndPendingRequestsCannotSpawnTools() {
        var request = event("run", 0, MODEL_REQUEST, new Scalar("question"));
        reject(
                List.of(
                        request,
                        event("run", 1, MODEL_ERROR, new Scalar("failure")),
                        event("run", 2, TOOL_CALL, new Scalar("args")),
                        event("run", 3, TOOL_RESULT, new Scalar("result"))),
                3);
        reject(
                List.of(
                        request,
                        event("run", 1, TOOL_CALL, new Scalar("args")),
                        event("run", 2, TOOL_RESULT, new Scalar("result")),
                        event("run", 3, MODEL_RESPONSE, new Scalar("response"))),
                2);
    }

    @Test
    void aSuccessfulRetryCanSpawnAToolWithoutCreatingAnotherOccurrence() {
        var first = new Invocation("m", null, "turn", null, null, 0);
        var retry = new Invocation("m", null, "turn", null, null, 1);
        accept(
                "retry",
                List.of(
                        observation(0, MODEL_REQUEST, first),
                        observation(1, MODEL_ERROR, first),
                        observation(2, MODEL_REQUEST, retry),
                        observation(3, MODEL_RESPONSE, retry),
                        event("run", 4, TOOL_CALL, new Scalar("args")),
                        event("run", 5, TOOL_RESULT, new Scalar("result"))));
    }

    @Test
    void repeatedOperationsCannotMixOccurrencePoliciesOrReuseAnAddress() {
        var single = new Invocation("a", null, "turn", null, null, 0);
        var keyed = new Invocation("b", null, "turn", "first", null, 0);
        var positional = new Invocation("c", null, "turn", null, 0, 0);
        var all = List.of(single, keyed, positional);
        for (var first : all) {
            for (var second : all) {
                if (first != second) reject(turns(first, second), 3);
            }
            var duplicate =
                    new Invocation(
                            "duplicate", null, "turn", first.occurrenceKey(), first.position(), 0);
            reject(turns(first, duplicate), 3);
        }
        accept("stable", turns(keyed, new Invocation("d", null, "turn", "second", null, 0)));
        accept("positional", turns(positional, new Invocation("e", null, "turn", null, 1, 0)));
        accept("independent", turns(single, new Invocation("f", null, "other", "first", null, 0)));
    }

    @Test
    void positionalOccurrencesMustStartAtZeroAndCannotReverseOrder() {
        var first = new Invocation("a", null, "turn", null, 1, 0);
        var second = new Invocation("b", null, "turn", null, 0, 0);
        reject(turns(first, second), 1);
    }

    @Test
    void positionalOccurrencesCannotSkipIndices() {
        var first = new Invocation("a", null, "turn", null, 0, 0);
        var second = new Invocation("b", null, "turn", null, 2, 0);
        reject(turns(first, second), 3);
    }

    @Test
    void positionalRetryDoesNotAdvanceOccurrence() {
        var first = new Invocation("a", null, "turn", null, 0, 0);
        var retry = new Invocation("a", null, "turn", null, 0, 1);
        var second = new Invocation("b", null, "turn", null, 1, 0);
        accept(
                "retry",
                List.of(
                        observation(0, MODEL_REQUEST, first),
                        observation(1, MODEL_ERROR, first),
                        observation(2, MODEL_REQUEST, retry),
                        observation(3, MODEL_RESPONSE, retry),
                        observation(4, MODEL_REQUEST, second),
                        observation(5, MODEL_RESPONSE, second)));
    }

    @Test
    void positionsRestartForEachParentAndOperation() {
        var a = new Invocation("a", null, "turn", null, 0, 0);
        var b = new Invocation("b", null, "other", null, 0, 0);
        var toolA = new Invocation("ta", "a", "find", null, 0, 0);
        var toolB = new Invocation("tb", "b", "find", null, 0, 0);
        accept("positions", turnsWithTools(a, toolA, b, toolB));
    }

    @Test
    void occurrencePolicyIsScopedToTheParent() {
        var a = new Invocation("a", null, "turn", "first", null, 0);
        var b = new Invocation("b", null, "turn", "second", null, 0);
        var toolA = new Invocation("ta", "a", "find", "lookup", null, 0);
        var toolB = new Invocation("tb", "b", "find", null, 0, 0);
        accept("parents", turnsWithTools(a, toolA, b, toolB));
    }

    private static List<ExecutionEvent> turnsWithTools(
            Invocation a, Invocation toolA, Invocation b, Invocation toolB) {
        return List.of(
                observation(0, MODEL_REQUEST, a),
                observation(1, MODEL_RESPONSE, a),
                observation(2, TOOL_CALL, toolA),
                observation(3, TOOL_RESULT, toolA),
                observation(4, MODEL_REQUEST, b),
                observation(5, MODEL_RESPONSE, b),
                observation(6, TOOL_CALL, toolB),
                observation(7, TOOL_RESULT, toolB));
    }

    private static List<ExecutionEvent> turns(Invocation first, Invocation second) {
        return List.of(
                observation(0, MODEL_REQUEST, first),
                observation(1, MODEL_RESPONSE, first),
                observation(2, MODEL_REQUEST, second),
                observation(3, MODEL_RESPONSE, second));
    }

    private static ExecutionEvent observation(
            int index, ExecutionEvent.Kind kind, Invocation invocation) {
        var e = event("run", index, kind, new Scalar("value"));
        return new ExecutionEvent(
                e.scenarioId(),
                e.executionId(),
                e.eventId(),
                e.sequence(),
                invocation,
                kind,
                e.provenance(),
                e.target(),
                e.timestamp(),
                null,
                null,
                e.payload());
    }

    private void reject(List<ExecutionEvent> events, int line) {
        var error =
                fails(
                        RECORDING_INVALID,
                        () -> store(root).record("invalid", "run", SUCCEEDED, events, INLINE));
        assertEquals(line, error.eventNumber());
        assertFalse(Files.exists(root.resolve("demo/recordings/invalid")));
    }

    private void accept(String id, List<ExecutionEvent> events) {
        var store = store(root);
        store.record(id, "run", SUCCEEDED, events, INLINE);
        assertEquals(events, store.forPromotion(id, Set.of()).events());
    }
}
