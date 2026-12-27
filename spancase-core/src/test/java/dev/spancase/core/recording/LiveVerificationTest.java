package dev.spancase.core.recording;

import static dev.spancase.core.contract.ContractResult.Status.*;
import static dev.spancase.core.contract.Contracts.*;
import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.recording.RecordingStoreTest.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.spancase.core.contract.ContractResult;
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.ExecutionEvent.Provenance;
import dev.spancase.core.event.Invocation;
import dev.spancase.core.event.Payload;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class LiveVerificationTest {
    @TempDir Path root;

    private static List<ExecutionEvent> withOutput(Provenance source) {
        var events = new ArrayList<>(pair("current"));
        events.add(
                new ExecutionEvent(
                        "demo",
                        "current",
                        "output",
                        2,
                        new Invocation("output", null, "output", null, null, 0),
                        FINAL_OUTPUT,
                        source,
                        null,
                        Instant.EPOCH,
                        null,
                        null,
                        new Payload.Scalar("ok")));
        return events;
    }

    @ParameterizedTest
    @EnumSource(
            value = Provenance.class,
            names = {"RECORDED", "STUBBED"})
    void rejectsNonLiveOutputEvenWhenItSatisfiesTheSchema(Provenance source) {
        var execution = InteractionPlan.live().open(store(root), "current");
        var rules = of(output("answer", "{\"const\":\"ok\"}"));
        var error =
                assertThrows(
                        StrategyException.class,
                        () -> execution.verify(() -> withOutput(source), rules));
        assertEquals(StrategyException.Code.OUTPUT_BINDING_MISMATCH, error.code());
    }

    @Test
    void evaluatesOnlyAvailableCurrentOutput() {
        var execution = InteractionPlan.live().open(store(root), "current");
        var rules = of(output("answer", "{\"const\":\"ok\"}"));
        assertEquals(
                PASSED,
                execution.verify(() -> withOutput(Provenance.LIVE), rules).getFirst().status());
        assertEquals(
                NOT_EVALUATED, execution.verify(() -> pair("current"), rules).getFirst().status());
        var restricted = InteractionPlan.live().open(new RecordingStore(root, "demo"), "current");
        assertEquals(
                NOT_EVALUATED,
                restricted.verify(() -> withOutput(Provenance.LIVE), rules).getFirst().status());
    }

    @Test
    void deterministicChecksIgnoreAnswerWordingAndDetectHandledErrors() {
        var execution = InteractionPlan.live().open(store(root), "current");
        var rules = of(count("turns", modelCalls(), 1, 1), noModelErrors("healthy"));
        var request = pair("current").getFirst();
        var first = execution.verify(() -> pair("current"), rules);
        var second =
                execution.verify(
                        () ->
                                List.of(
                                        request,
                                        event(
                                                "current",
                                                1,
                                                MODEL_RESPONSE,
                                                new Payload.Scalar("different text"))),
                        rules);
        assertEquals(first, second);
        assertTrue(first.stream().allMatch(result -> result.status() == PASSED));
        var failure =
                execution.verify(
                        () ->
                                List.of(
                                        request,
                                        event(
                                                "current",
                                                1,
                                                MODEL_ERROR,
                                                new Payload.Scalar("private"))),
                        rules);
        assertEquals(PASSED, failure.getFirst().status());
        assertEquals(FAILED, failure.getLast().status());
        var finding = failure.getLast().findings().getFirst();
        assertEquals(ContractResult.Code.UNEXPECTED_MODEL_ERROR, finding.code());
        assertEquals(1L, finding.sequence());
        assertFalse(failure.toString().contains("private"));
        assertFalse(Files.exists(root.resolve("demo")));
    }

    @Test
    void rejectsMissingIncompleteForeignOrWronglySourcedObservations() {
        var execution = InteractionPlan.live().open(store(root), "current");
        var rules = of(prohibit("no-delete", tool("delete_customer")));
        assertEquals(
                StrategyException.Code.LIVE_MODEL_NOT_OBSERVED,
                assertThrows(StrategyException.class, () -> execution.verify(List::of, rules))
                        .code());
        fails(
                RecordingException.Code.RECORDING_INCOMPLETE,
                () -> execution.verify(() -> List.of(pair("current").getFirst()), rules));
        fails(
                RecordingException.Code.RECORDING_INVALID,
                () -> execution.verify(() -> pair("other"), rules));
        assertEquals(
                StrategyException.Code.TOOL_BINDING_MISMATCH,
                assertThrows(
                                StrategyException.class,
                                () -> execution.verify(LiveVerificationTest::withLiveTool, rules))
                        .code());
    }

    private static List<ExecutionEvent> withLiveTool() {
        var events = new ArrayList<>(pair("current"));
        events.add(event("current", 2, TOOL_CALL, new Payload.Scalar("private")));
        events.add(event("current", 3, TOOL_RESULT, new Payload.Scalar("result")));
        return events;
    }

    @Test
    void metadataOnlyCannotSupplyHiddenArgumentEvidence() {
        var execution =
                InteractionPlan.live(InteractionPlan.Tool.LIVE)
                        .open(new RecordingStore(root, "demo"), "current");
        var results =
                execution.verify(
                        LiveVerificationTest::withLiveTool,
                        of(
                                require("find-call", tool("find")),
                                arguments("find-input", "find", "true")));
        assertEquals(PASSED, results.getFirst().status());
        assertEquals(NOT_EVALUATED, results.getLast().status());
        assertEquals(
                ContractResult.Code.CONTRACT_EVIDENCE_UNAVAILABLE,
                results.getLast().findings().getFirst().code());
        assertFalse(Files.exists(root.resolve("demo")));
    }
}
