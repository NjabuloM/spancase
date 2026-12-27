package dev.spancase.core.recording;

import static dev.spancase.core.contract.Contracts.*;
import static dev.spancase.core.event.EventJson.parseValue;
import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.event.ExecutionEvent.Outcome.*;
import static dev.spancase.core.recording.BehaviorDiff.Category.*;
import static dev.spancase.core.recording.BehaviorDiff.Reason.*;
import static dev.spancase.core.recording.RecordingStore.Storage.INLINE;
import static org.junit.jupiter.api.Assertions.*;

import dev.spancase.core.contract.ContractResult;
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.ExecutionEvent.*;
import dev.spancase.core.event.Invocation;
import dev.spancase.core.event.Payload;
import dev.spancase.core.event.Payload.*;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class BehaviorDiffTest {
    @TempDir Path root;
    private RecordingStore store;

    @BeforeEach
    void setup() {
        store = withPolicy(Set.of("contact"), Map.of());
    }

    private RecordingStore withPolicy(Set<String> redactedPaths, Map<String, String> patterns) {
        return new RecordingStore(
                root,
                "demo",
                new CapturePolicy(
                        EnumSet.allOf(CapturePolicy.Category.class),
                        Set.of(
                                "country",
                                "temperature",
                                "value",
                                "contact",
                                "messages",
                                "role",
                                "callId",
                                "requestId",
                                "toolCalls",
                                "arguments"),
                        Map.of(),
                        redactedPaths,
                        patterns));
    }

    private static final class Run {
        final String id;
        final List<ExecutionEvent> events = new ArrayList<>();
        final Instant start;
        String parent;

        Run(String id) {
            this.id = id;
            start = Instant.EPOCH.plusSeconds(id.equals("old") ? 0 : 3600);
        }

        void event(Invocation invocation, Kind kind, Target target, Payload payload) {
            int i = events.size();
            events.add(
                    new ExecutionEvent(
                            "demo",
                            id,
                            id + i,
                            i,
                            invocation,
                            kind,
                            Provenance.LIVE,
                            target,
                            start.plusSeconds(i),
                            null,
                            new Trace(id, id + i),
                            payload));
        }

        Run model(String key, Payload input) {
            return model(key, input, new Model("provider", "small"), 0, MODEL_RESPONSE);
        }

        Run model(String key, Payload input, Model model, int attempt, Kind outcome) {
            parent = id + key;
            var invocation = new Invocation(parent, null, "turn", key, null, attempt);
            event(invocation, MODEL_REQUEST, model, input);
            event(invocation, outcome, model, new Scalar(id));
            return this;
        }

        Run tool(String key, String name, Payload input, Kind outcome) {
            var invocation = new Invocation(parent + key, parent, "task", key, null, 0);
            event(invocation, TOOL_CALL, new Tool(name), input);
            event(invocation, outcome, new Tool(name), new Scalar(id));
            return this;
        }

        Run output(Payload value) {
            event(
                    new Invocation(id + "out", null, "out", null, null, 0),
                    FINAL_OUTPUT,
                    null,
                    value);
            return this;
        }

        void save(RecordingStore store, Outcome outcome) {
            store.record(id, id, outcome, events, INLINE);
        }
    }

    private static ObjectValue value(Object value) {
        return new ObjectValue(Map.of("value", new Scalar(value)), Set.of());
    }

    private void approve(Run run) {
        run.save(store, SUCCEEDED);
        store.update(run.id, of());
    }

    private static List<BehaviorDiff.Category> categories(BehaviorDiff report) {
        return report.changes().stream().map(BehaviorDiff.Change::category).toList();
    }

    private void checkModelDiff(
            RecordingStore reader, Run current, boolean drift, BehaviorDiff.Reason... gaps) {
        current.save(store, SUCCEEDED);
        var candidate = reader.diff(current.id, Normalization.NONE);
        var execution = InteractionPlan.live().openDiff(reader, current.id, Normalization.NONE);
        var live = execution.diff(() -> current.events, of()).diff();
        assertEquals(candidate, live);
        assertEquals(drift ? List.of(MODEL_REQUEST_DRIFT) : List.of(), categories(candidate));
        assertEquals(
                List.of(gaps),
                candidate.unavailable().stream().map(BehaviorDiff.Gap::reason).toList());
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            textBlock =
                    """
            {} | {"requestId":"generated"}
            {"messages":[{"role":"tool"}]} | {"messages":[{"role":"tool","callId":"generated"}]}
            {"messages":[{"role":"assistant","toolCalls":[{}]}]} | {"messages":[{"role":"assistant","toolCalls":[{"callId":"generated"}]}]}
            """)
    void oneSidedRedactedCorrelationIdOnlyLeavesAnEvidenceGap(String before, String after) {
        approve(new Run("old").model("a", parseValue(before)));
        var reader = withPolicy(Set.of("requestId", "callId"), Map.of());
        checkModelDiff(
                reader, new Run("new").model("a", parseValue(after)), false, INCOMPLETE_PAYLOAD);
    }

    @Test
    void missingCorrelationIdIgnoresAnOmittedLeafButPreservesStructuredChanges() {
        approve(new Run("old").model("a", parseValue("{}")));
        var omitted = new ObjectValue(Map.of("requestId", new Omitted("disabled")), Set.of());
        checkModelDiff(store, new Run("omitted").model("a", omitted), false, INCOMPLETE_PAYLOAD);
        var structured = new ObjectValue(Map.of("requestId", value(1)), Set.of());
        checkModelDiff(store, new Run("structured").model("a", structured), true);
    }

    @Test
    void redactedCorrelationIdDoesNotHideSiblingDrift() {
        approve(new Run("old").model("a", value(1)));
        var reader = withPolicy(Set.of("requestId"), Map.of());
        var changed = parseValue("{\"requestId\":\"generated\",\"value\":2}");
        checkModelDiff(reader, new Run("new").model("a", changed), true, INCOMPLETE_PAYLOAD);
    }

    @Test
    void hiddenProfileLimitsComparisonToSharedSettingsAndVisibleModelLabels() {
        approve(new Run("old").model("a", value(1)));
        var reader = withPolicy(Set.of(), Map.of("mask", "effective-v1"));
        var model = new Model("provider", "small", "effective-v1");
        var extra = parseValue("{\"value\":1,\"temperature\":0.5}");
        checkModelDiff(
                reader,
                new Run("extra").model("a", extra, model, 0, MODEL_RESPONSE),
                false,
                MODEL_METADATA_WITHHELD);
        checkModelDiff(
                reader,
                new Run("changed").model("a", value(2), model, 0, MODEL_RESPONSE),
                true,
                MODEL_METADATA_WITHHELD);
        var larger = new Model("provider", "large", "effective-v1");
        checkModelDiff(
                reader,
                new Run("renamed").model("a", value(1), larger, 0, MODEL_RESPONSE),
                true,
                MODEL_METADATA_WITHHELD);
    }

    @Test
    void matchingVisibleProfilesDetectAddedSettingsEvenWhenProviderIsHidden() {
        var model = new Model("provider", "small", "effective-v1");
        approve(new Run("old").model("a", value(1), model, 0, MODEL_RESPONSE));
        var extra = parseValue("{\"value\":1,\"temperature\":0.5}");
        checkModelDiff(store, new Run("visible").model("a", extra, model, 0, MODEL_RESPONSE), true);
        var reader = withPolicy(Set.of(), Map.of("mask", "provider"));
        checkModelDiff(
                reader,
                new Run("masked").model("a", extra, model, 0, MODEL_RESPONSE),
                true,
                MODEL_METADATA_WITHHELD);
    }

    @Test
    void comparesKeyedCallsWithinTheirParentsAndReviewsTheExactCandidateBeforePromotion() {
        approve(
                new Run("old")
                        .model("a", value("private"))
                        .tool("first", "find", value(1), TOOL_RESULT)
                        .tool("second", "find", value(2), TOOL_RESULT)
                        .model("b", value(3))
                        .tool("first", "find", value(4), TOOL_RESULT)
                        .output(value("old wording")));
        new Run("new")
                .model("a", value("different"))
                .tool("extra", "insert", value(5), TOOL_RESULT)
                .tool("second", "find", value(2), TOOL_RESULT)
                .tool("first", "find", value(9), TOOL_ERROR)
                .model("b", value(3))
                .tool("first", "delete", value(4), TOOL_RESULT)
                .output(value(42))
                .save(store, FAILED);
        var report = store.diff("new", Normalization.NONE);
        assertEquals(EnumSet.allOf(BehaviorDiff.Category.class), Set.copyOf(categories(report)));
        assertEquals(1, Collections.frequency(categories(report), INVOCATION_ORDER));
        assertEquals(2, Collections.frequency(categories(report), EXECUTION_OUTCOME));
        assertEquals(2, Collections.frequency(categories(report), EXECUTION_BUDGET));
        assertTrue(
                report.changes()
                        .contains(
                                new BehaviorDiff.Change(
                                        ARGUMENT_DRIFT, TOOL_CALL, 2L, 6L, null, null)));
        assertTrue(
                report.changes()
                        .contains(
                                new BehaviorDiff.Change(
                                        EXECUTION_BUDGET, TOOL_CALL, null, null, "3", "4")));
        assertTrue(
                report.changes()
                        .contains(
                                new BehaviorDiff.Change(
                                        EXECUTION_BUDGET, null, null, null, "PT10S", "PT12S")));
        assertTrue(report.unavailable().isEmpty());
        assertFalse(report.toString().contains("private"));
        assertEquals("old", store.baseline().recordingId());
        assertThrows(RecordingException.class, () -> store.update("new", of(noToolErrors("safe"))));
        assertEquals("old", store.baseline().recordingId());
    }

    private static Run correlated(String id) {
        var message =
                new ObjectValue(
                        Map.of(
                                "role",
                                new Scalar("assistant"),
                                "toolCalls",
                                new ArrayValue(
                                        List.of(
                                                new ObjectValue(
                                                        Map.of("callId", new Scalar(id)),
                                                        Set.of())))),
                        Set.of());
        var input =
                new ObjectValue(
                        Map.of(
                                "requestId",
                                new Scalar(id),
                                "messages",
                                new ArrayValue(List.of(message)),
                                "value",
                                new Scalar(id)),
                        Set.of());
        return new Run(id)
                .model("turn", input)
                .tool("x", "find", value(id), TOOL_RESULT)
                .output(value(id));
    }

    @Test
    void ignoresOnlyVolatileMetadataConfiguredScalarsAndOutputWording() {
        approve(correlated("old"));
        correlated("new").save(store, SUCCEEDED);
        assertEquals(
                List.of(MODEL_REQUEST_DRIFT, ARGUMENT_DRIFT),
                categories(store.diff("new", Normalization.NONE)));
        var rules = new Normalization(Set.of("/value"), Map.of("find", Set.of("/value")));
        var report = store.diff("new", rules);
        assertTrue(report.changes().isEmpty(), report::toString);
        assertTrue(report.unavailable().isEmpty(), report::toString);
        assertEquals("old", store.baseline().recordingId());
        store.update("new", of(require("lookup", tool("find"))));
        assertEquals("new", store.baseline().recordingId());
    }

    private static ObjectValue partial(String country) {
        var fields =
                new ObjectValue(
                        Map.of(
                                "country",
                                new Scalar(country),
                                "contact",
                                new Scalar("private"),
                                "unsafe-field",
                                new Scalar("secret")),
                        Set.of());
        return new ObjectValue(
                Map.of("value", new ArrayValue(List.of(new Omitted("hidden"), fields))), Set.of());
    }

    @Test
    void comparesVisibleSiblingsWhileKeepingSeparateGapsEvenForMatchingSubsets() {
        approve(
                new Run("old")
                        .model("a", partial("ZA"))
                        .tool("x", "find", partial("ZA"), TOOL_RESULT)
                        .output(partial("ZA")));
        new Run("new")
                .model("a", partial("KE"))
                .tool("x", "find", partial("KE"), TOOL_RESULT)
                .output(partial("KE"))
                .save(store, SUCCEEDED);
        var report = store.diff("new", Normalization.NONE);
        assertEquals(List.of(MODEL_REQUEST_DRIFT, ARGUMENT_DRIFT), categories(report));
        assertEquals(
                List.of(MODEL_REQUEST_DRIFT, ARGUMENT_DRIFT, OUTPUT_STRUCTURE),
                report.unavailable().stream().map(BehaviorDiff.Gap::category).toList());
        assertTrue(
                report.unavailable().stream()
                        .allMatch(
                                g ->
                                        g.baselineAvailability() == Availability.PARTIAL
                                                && g.currentAvailability()
                                                        == Availability.PARTIAL));
        for (var text :
                List.of("ZA", "KE", "contact", "secret", "country", "unsafe-field", "private"))
            assertFalse(report.toString().contains(text));
        var self = store.diff("old", Normalization.NONE);
        assertTrue(self.changes().isEmpty());
        assertEquals(3, self.unavailable().size());
    }

    @Test
    void retriesCountSeparatelyWithoutShiftingFollowingCalls() {
        var model = new Model("provider", "small");
        approve(new Run("old").model("a", value(1)).model("b", value(2)));
        new Run("new")
                .model("a", value(1), model, 0, MODEL_ERROR)
                .model("a", value(1), model, 1, MODEL_RESPONSE)
                .model("b", value(2))
                .save(store, SUCCEEDED);
        assertEquals(
                List.of(EXECUTION_OUTCOME, ADDED_INVOCATION, EXECUTION_BUDGET, EXECUTION_BUDGET),
                categories(store.diff("new", Normalization.NONE)));
    }

    @Test
    void distinguishesModelChangesFromDifferencesInInputCoverage() {
        approve(new Run("old").model("a", value(1)));
        new Run("profile")
                .model(
                        "a",
                        new ObjectValue(
                                Map.of("value", new Scalar(1), "country", new Scalar("ZA")),
                                Set.of()),
                        new Model("provider", "small", "effective-v1"),
                        0,
                        MODEL_RESPONSE)
                .save(store, SUCCEEDED);
        var profile = store.diff("profile", Normalization.NONE);
        assertTrue(profile.changes().isEmpty());
        assertEquals(
                BehaviorDiff.Reason.DIFFERENT_INPUT_PROFILE,
                profile.unavailable().getFirst().reason());
        new Run("changed")
                .model(
                        "a",
                        value(2),
                        new Model("provider", "small", "effective-v1"),
                        0,
                        MODEL_RESPONSE)
                .save(store, SUCCEEDED);
        assertEquals(
                List.of(MODEL_REQUEST_DRIFT),
                categories(store.diff("changed", Normalization.NONE)));
        new Run("other")
                .model("a", value(1), new Model("provider", "large"), 0, MODEL_RESPONSE)
                .save(store, SUCCEEDED);
        assertEquals(
                List.of(MODEL_REQUEST_DRIFT), categories(store.diff("other", Normalization.NONE)));
        var stricter =
                new RecordingStore(
                        root,
                        "demo",
                        new CapturePolicy(
                                Set.of(),
                                Set.of("value"),
                                Map.of(),
                                Set.of("value"),
                                Map.of("mask", "small|large")));
        var hidden = stricter.diff("other", Normalization.NONE);
        assertTrue(hidden.changes().isEmpty());
        assertEquals(
                List.of(
                        BehaviorDiff.Reason.MODEL_METADATA_WITHHELD,
                        BehaviorDiff.Reason.INCOMPLETE_PAYLOAD),
                hidden.unavailable().stream().map(BehaviorDiff.Gap::reason).toList());
    }

    @Test
    void metadataOnlyLiveRunDoesNotCompareRawValuesOrBypassVerification() {
        approve(new Run("old").model("a", value(1)));
        var execution =
                InteractionPlan.live()
                        .openDiff(new RecordingStore(root, "demo"), "new", Normalization.NONE);
        var current = new Run("new").model("a", value(2));
        var report = execution.diff(() -> current.events, of()).diff();
        assertTrue(report.changes().isEmpty());
        assertEquals(Availability.OMITTED, report.unavailable().getFirst().currentAvailability());
        assertEquals(
                StrategyException.Code.LIVE_MODEL_NOT_OBSERVED,
                assertThrows(StrategyException.class, () -> execution.diff(List::of, of())).code());
        assertThrows(
                IllegalStateException.class,
                () ->
                        InteractionPlan.live()
                                .open(store, "new")
                                .diff(() -> fail("cannot run without a pinned baseline"), of()));
    }

    @Test
    void ignoresAbsoluteTimesButReportsClockReversalAndMissingObservations() {
        approve(new Run("old").model("a", value(1)));
        var run = new Run("new").model("a", value(1));
        var last = run.events.getLast();
        run.events.set(
                1,
                new ExecutionEvent(
                        "demo",
                        run.id,
                        last.eventId(),
                        1,
                        last.invocation(),
                        last.kind(),
                        last.provenance(),
                        last.target(),
                        run.start.minusSeconds(1),
                        null,
                        null,
                        last.payload()));
        run.save(store, SUCCEEDED);
        var report = store.diff("new", Normalization.NONE);
        assertTrue(report.changes().isEmpty());
        assertEquals(BehaviorDiff.Reason.CLOCK_REVERSED, report.unavailable().getFirst().reason());
        new Run("empty").save(store, SUCCEEDED);
        assertEquals(
                BehaviorDiff.Reason.NO_OBSERVATIONS,
                store.diff("empty", Normalization.NONE).unavailable().getFirst().reason());
    }

    @Test
    void normalizationCannotHideNestedChangesOrInventEvidenceForSuppressedKeys() {
        var left = new ObjectValue(Map.of("value", new Scalar("one")), Set.of());
        var right = new ObjectValue(Map.of("value", value("two")), Set.of());
        var hidden = new ObjectValue(Map.of(), Set.of("withheld"));
        approve(
                new Run("old")
                        .model("a", hidden)
                        .tool("x", "find", left, TOOL_RESULT)
                        .output(new ArrayValue(List.of(partial("ZA"), value(1)))));
        new Run("new")
                .model("a", left)
                .tool("x", "find", right, TOOL_RESULT)
                .output(new ArrayValue(List.of(partial("ZA"), value(true))))
                .save(store, SUCCEEDED);
        var rules = new Normalization(Set.of(), Map.of("find", Set.of("/value")));
        var report = store.diff("new", rules);
        assertEquals(List.of(ARGUMENT_DRIFT, OUTPUT_STRUCTURE), categories(report));
        assertEquals(
                List.of(MODEL_REQUEST_DRIFT, OUTPUT_STRUCTURE),
                report.unavailable().stream().map(BehaviorDiff.Gap::category).toList());
    }

    @Test
    void liveDiffPinsBaselineFinishesOnceAndReportsContractsIndependently() {
        approve(new Run("old").model("a", value(1)));
        var plan = InteractionPlan.live(InteractionPlan.Tool.LIVE);
        var execution = plan.openDiff(store, "new", Normalization.NONE);
        var current = new Run("new").model("a", value(2)).tool("x", "find", value(9), TOOL_RESULT);
        current.save(store, SUCCEEDED);
        store.update("new", of());
        var finishes = new ArrayList<String>();
        var result =
                execution.diff(
                        () -> {
                            finishes.add("done");
                            return current.events;
                        },
                        of(prohibit("blocked", tool("find")), noModelErrors("healthy")));
        assertEquals(List.of("done"), finishes);
        assertEquals("old", result.diff().baselineId());
        assertTrue(categories(result.diff()).contains(MODEL_REQUEST_DRIFT));
        assertEquals(ContractResult.Status.FAILED, result.contracts().getFirst().status());
        assertEquals(ContractResult.Status.PASSED, result.contracts().getLast().status());
        assertEquals("new", store.baseline().recordingId());
    }
}
