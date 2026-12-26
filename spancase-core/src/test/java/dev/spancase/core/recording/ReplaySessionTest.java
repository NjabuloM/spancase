package dev.spancase.core.recording;

import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.event.ExecutionEvent.Outcome.SUCCEEDED;
import static dev.spancase.core.recording.RecordingStoreTest.*;
import static dev.spancase.core.recording.RequestMatcher.Code.*;
import static dev.spancase.core.recording.RequestMatcher.DriftPolicy.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.spancase.core.event.*;
import dev.spancase.core.event.ExecutionEvent.Kind;
import dev.spancase.core.event.Payload.*;
import dev.spancase.core.recording.RequestMatcher.*;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;

class ReplaySessionTest {
    @TempDir Path root;

    private static ExecutionEvent observation(
            int index, Kind kind, Invocation id, Payload payload) {
        var base = event("run", index, kind, payload);
        // Non-contiguous sequences detect accidental indexing by line number.
        return new ExecutionEvent(
                "demo",
                "run",
                base.eventId(),
                10 + index * 3L,
                id,
                kind,
                base.provenance(),
                base.target(),
                base.timestamp(),
                null,
                null,
                payload);
    }

    private static List<ExecutionEvent> retries(int gap) {
        var kinds =
                List.of(
                        MODEL_REQUEST,
                        MODEL_ERROR,
                        MODEL_REQUEST,
                        MODEL_RESPONSE,
                        TOOL_CALL,
                        TOOL_ERROR,
                        TOOL_CALL,
                        TOOL_RESULT);
        var events = new ArrayList<ExecutionEvent>();
        for (int i = 0; i < kinds.size(); i++) {
            int attempt = i % 4 / 2;
            var id =
                    i < 4
                            ? new Invocation("m", null, "turn", null, null, attempt)
                            : new Invocation("t", "m", "find", null, null, attempt);
            Payload payload = new Scalar("entry-" + i);
            if (i == gap)
                payload =
                        switch (kinds.get(i)) {
                            case TOOL_CALL ->
                                    new ObjectValue(
                                            Map.of("value", new Redacted("mandatory-v1")),
                                            Set.of());
                            case MODEL_REQUEST, MODEL_RESPONSE -> new Omitted("capture-disabled");
                            default -> new Redacted("mandatory-v1");
                        };
            events.add(observation(i, kinds.get(i), id, payload));
        }
        return events;
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 3, 4, 5, 6, 7})
    void preflightChecksEveryRequiredPayloadBeforeTheFirstRequest(int gap) {
        var store = store(root);
        store.record("example", "run", SUCCEEDED, retries(gap), RecordingStore.Storage.EXTERNAL);
        for (var drift : DriftPolicy.values()) {
            var error =
                    fails(
                            RecordingException.Code.RECORDING_PAYLOAD_UNAVAILABLE,
                            () -> store.replay("example", drift, Normalization.NONE));
            assertEquals(gap + 1, error.eventNumber());
            assertFalse(error.getMessage().contains("entry-"));
        }
    }

    @Test
    void customAdapterEvidenceMustRespectTheSelectedBoundaries() {
        var model = retries(-1).getFirst();
        var tool = retries(-1).getLast();
        var offline =
                InteractionPlan.baseline(
                        InteractionPlan.Model.RECORDED, InteractionPlan.Tool.RECORDED);
        assertEquals(
                StrategyException.Code.MODEL_BINDING_MISMATCH,
                assertThrows(StrategyException.class, () -> offline.validateSource(model)).code());
        assertEquals(
                StrategyException.Code.TOOL_BINDING_MISMATCH,
                assertThrows(
                                StrategyException.class,
                                () -> InteractionPlan.live().validateSource(tool))
                        .code());
        assertEquals(
                StrategyException.Code.TOOL_EXECUTION_DENIED,
                assertThrows(
                                StrategyException.class,
                                () ->
                                        InteractionPlan.live(InteractionPlan.Tool.DENY)
                                                .validateSource(tool))
                        .code());
    }

    @Test
    void liveParentBindsByAddressWithoutRequiringRecordedModelRetries() {
        var store = store(root);
        var events = retries(1);
        store.record("example", "run", SUCCEEDED, events, RecordingStore.Storage.INLINE);
        var plan =
                InteractionPlan.fixture(
                        "example", InteractionPlan.Model.LIVE, InteractionPlan.Tool.RECORDED);
        var session = plan.open(store, "run").replay().orElseThrow();
        assertThrows(IllegalStateException.class, () -> session.next(events.getFirst()));
        session.bindLiveModel(events.getFirst());
        var changed = new Invocation("m", null, "different", null, null, 0);
        var duplicate = new Invocation("other", null, "turn", null, null, 0);
        for (var invocation : List.of(changed, duplicate)) {
            var request = observation(0, MODEL_REQUEST, invocation, new Scalar("question"));
            assertThrows(IllegalStateException.class, () -> session.bindLiveModel(request));
        }
        assertEquals(
                REPLAY_UNCONSUMED_INTERACTION,
                assertThrows(Failure.class, session::verifyComplete).code());
        assertEquals(events.get(5), session.next(events.get(4)));
        assertEquals(
                REPLAY_UNCONSUMED_ATTEMPT,
                assertThrows(Failure.class, session::verifyComplete).code());
        assertEquals(events.get(7), session.next(events.get(6)));
        session.verifyComplete();
    }

    @Test
    void modelOnlyReplaySkipsToolGapsAndStillRequiresEveryModelAttempt() {
        var store = store(root);
        var events = retries(4);
        store.record("example", "run", SUCCEEDED, events, RecordingStore.Storage.INLINE);
        var plan =
                InteractionPlan.fixture(
                        "example", InteractionPlan.Model.RECORDED, InteractionPlan.Tool.DENY);
        var session = plan.open(store, "run").replay().orElseThrow();
        assertThrows(IllegalStateException.class, () -> session.bindLiveModel(events.getFirst()));
        assertEquals(events.get(1), session.next(events.getFirst()));
        assertEquals(
                REPLAY_UNCONSUMED_ATTEMPT,
                assertThrows(Failure.class, session::verifyComplete).code());
        assertEquals(events.get(3), session.next(events.get(2)));
        assertThrows(IllegalStateException.class, () -> session.next(events.get(4)));
        session.verifyComplete();
    }

    @Test
    void preflightRechecksCurrentReadRestrictions() {
        store(root).record("example", "run", SUCCEEDED, retries(-1), RecordingStore.Storage.INLINE);
        var policy =
                new CapturePolicy(
                        Set.of(), Set.of(), Map.of(), Set.of(), Map.of("hide", "entry-7"));
        var current = new RecordingStore(root, "demo", policy);
        var error =
                fails(
                        RecordingException.Code.RECORDING_PAYLOAD_UNAVAILABLE,
                        () -> current.replay("example"));
        assertEquals(8, error.eventNumber());
    }

    @Test
    void missingModelInputDependsOnDriftPolicy() {
        var store = store(root);
        var events = retries(2);
        store.record("example", "run", SUCCEEDED, events, RecordingStore.Storage.INLINE);
        var failure =
                assertThrows(
                        Failure.class, () -> store.replay("example", FAIL, Normalization.NONE));
        assertEquals(MODEL_REQUEST_DRIFT_UNAVAILABLE, failure.code());
        for (var drift : List.of(WARN, IGNORE)) {
            var replay = store.replay("example", drift, Normalization.NONE);
            assertEquals(events.get(1), replay.next(events.get(0)));
            assertEquals(events.get(3), replay.next(retries(-1).get(2)));
            if (drift == WARN)
                assertEquals(MODEL_REQUEST_DRIFT_UNAVAILABLE, replay.warnings().getFirst().code());
            else assertTrue(replay.warnings().isEmpty());
        }
    }

    @Test
    void adapterRejectionLeavesTheAttemptAndWarningsUntouched() {
        var store = store(root);
        var events = retries(0);
        store.record("example", "run", SUCCEEDED, events, RecordingStore.Storage.INLINE);
        var replay = store.replay("example");
        var request = events.getFirst();
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        replay.next(
                                request,
                                outcome -> {
                                    assertEquals(events.get(1), outcome);
                                    assertThrows(
                                            IllegalStateException.class,
                                            () -> replay.next(request));
                                    throw new IllegalArgumentException("incompatible outcome");
                                }));
        assertTrue(replay.warnings().isEmpty());
        assertEquals(events.get(1), replay.next(request));
        assertEquals(MODEL_REQUEST_DRIFT_UNAVAILABLE, replay.warnings().getFirst().code());
    }

    @Test
    void failedChecksNeverShiftOrConsumeAttempts() {
        var store = store(root);
        var events = retries(-1);
        store.record("example", "run", SUCCEEDED, events, RecordingStore.Storage.EXTERNAL);
        var replay = store.replay("example");
        assertEquals(
                REPLAY_UNMATCHED_ATTEMPT,
                assertThrows(Failure.class, () -> replay.next(events.get(2))).code());
        assertEquals(events.get(1), replay.next(events.getFirst()));
        assertEquals(
                REPLAY_DUPLICATE_CONSUMPTION,
                assertThrows(Failure.class, () -> replay.next(events.getFirst())).code());
        assertEquals(
                REPLAY_UNCONSUMED_ATTEMPT,
                assertThrows(Failure.class, replay::verifyComplete).code());
        assertEquals(events.get(3), replay.next(events.get(2)));
        var wrong = observation(4, TOOL_CALL, events.get(4).invocation(), new Scalar("changed"));
        assertEquals(
                REPLAY_TOOL_MISMATCH, assertThrows(Failure.class, () -> replay.next(wrong)).code());
        assertEquals(events.get(5), replay.next(events.get(4)));
        assertEquals(events.get(7), replay.next(events.get(6)));
        replay.verifyComplete();
    }

    @Test
    void pairsInterleavedSiblingOutcomesByInvocation() {
        var m = new Invocation("model", null, "plan", null, null, 0);
        var a = new Invocation("a", "model", "find", "first", null, 0);
        var b = new Invocation("b", "model", "find", "second", null, 0);
        var events =
                List.of(
                        observation(0, MODEL_REQUEST, m, new Scalar("question")),
                        observation(1, MODEL_RESPONSE, m, new Scalar("plan")),
                        observation(2, TOOL_CALL, a, new Scalar(1)),
                        observation(3, TOOL_CALL, b, new Scalar(2)),
                        observation(4, TOOL_RESULT, b, new Scalar("two")),
                        observation(5, TOOL_RESULT, a, new Scalar("one")));
        var store = store(root);
        store.record("example", "run", SUCCEEDED, events, RecordingStore.Storage.INLINE);
        var replay = store.replay("example");
        replay.next(events.getFirst());
        assertEquals(events.get(5), replay.next(events.get(2)));
        assertEquals(events.get(4), replay.next(events.get(3)));
        replay.verifyComplete();
    }

    @Test
    void jsonReconstructionRequiresCompleteValuesAndPreservesNestedTypes() {
        var value = EventJson.parseValue("{\"b\":[false,null,\"x\\\"y\"],\"a\":1.20}");
        assertEquals("{\"a\":1.2,\"b\":[false,null,\"x\\\"y\"]}", EventJson.writeValue(value));
        assertEquals(value, EventJson.parseValue(EventJson.writeValue(value)));
        assertThrows(
                EventJson.CodecException.class,
                () -> EventJson.writeValue(new ObjectValue(Map.of(), Set.of("withheld"))));
        assertThrows(
                EventJson.CodecException.class,
                () -> EventJson.writeValue(new ArrayValue(List.of(new Omitted("disabled")))));
    }
}
