package dev.spancase.junit.jupiter;

import static dev.spancase.core.contract.ContractResult.Status.*;
import static dev.spancase.core.contract.Contracts.*;
import static dev.spancase.core.event.ExecutionEvent.Provenance.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.spancase.core.contract.*;
import dev.spancase.core.event.Payload;
import dev.spancase.core.recording.*;
import dev.spancase.langchain4j.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.platform.engine.reporting.ReportEntry;
import org.junit.platform.launcher.*;
import org.junit.platform.launcher.core.*;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

/** Run real Jupiter invocations, including deliberately failing cases, and inspect the reports. */
@Execution(ExecutionMode.SAME_THREAD)
class SpanCaseExtensionTest {
    @TempDir Path root;
    private RecordingStore store;
    private final List<String> reports = new ArrayList<>();

    @BeforeEach
    void setup() {
        store =
                new RecordingStore(
                        root,
                        "lookup",
                        new CapturePolicy(
                                EnumSet.allOf(CapturePolicy.Category.class),
                                Set.of(
                                        "messages",
                                        "role",
                                        "content",
                                        "message",
                                        "toolCalls",
                                        "arguments",
                                        "name",
                                        "callId",
                                        "customerId"),
                                Map.of(),
                                Set.of(),
                                Map.of()));
    }

    private static final Operation LOOKUP = Operation.once("lookup");

    private static Operation turn() {
        return Operation.positional("turn");
    }

    private static String customer(ChatModel model, ToolExecutor tool, String prompt) {
        var plan = model.chat(UserMessage.from(prompt));
        var request = plan.aiMessage().toolExecutionRequests().getFirst();
        var result = tool.execute(request, null);
        return model.chat(ToolExecutionResultMessage.from(request, result)).aiMessage().text();
    }

    private static final class Script implements ChatModel {
        @Override
        public ChatResponse doChat(ChatRequest request) {
            if (request.messages().getLast() instanceof ToolExecutionResultMessage result)
                return ChatResponse.builder().aiMessage(AiMessage.from(result.text())).build();
            return ChatResponse.builder()
                    .aiMessage(
                            AiMessage.from(
                                    ToolExecutionRequest.builder()
                                            .name("lookup_customer")
                                            .id("call")
                                            .arguments("{\"customerId\":\"42\"}")
                                            .build()))
                    .build();
        }
    }

    private abstract static class Example {
        @RegisterExtension static SpanCaseExtension scenario;
    }

    private static String lookup(LangChain4jCapture capture) {
        var model = capture.model(new Script(), STUBBED, SpanCaseExtensionTest::turn);
        var tool = capture.tool((request, id) -> "Customer 42", STUBBED, () -> LOOKUP);
        return customer(model, tool, "private prompt");
    }

    private static String lookup(LangChain4jReplay replay) {
        return customer(
                replay.model(SpanCaseExtensionTest::turn),
                replay.tool(() -> LOOKUP),
                "private prompt");
    }

    static class RecordLookup extends Example {
        @Test
        void record(LangChain4jCapture capture) {
            assertEquals("Customer 42", lookup(capture));
        }
    }

    static class ReplayLookup extends Example {
        @Test
        void replay(LangChain4jReplay replay) {
            assertEquals("Customer 42", lookup(replay));
            assertEquals(6, replay.events().size());
        }
    }

    static class SwallowedMismatch extends Example {
        @Test
        void reject(LangChain4jReplay replay) {
            var request =
                    replay.model(SpanCaseExtensionTest::turn)
                            .chat(UserMessage.from("private prompt"))
                            .aiMessage()
                            .toolExecutionRequests()
                            .getFirst();
            assertThrows(
                    RequestMatcher.Failure.class,
                    () ->
                            replay.tool(() -> LOOKUP)
                                    .execute(
                                            request.toBuilder()
                                                    .arguments("{\"customerId\":\"private value\"}")
                                                    .build(),
                                            null));
        }
    }

    static class WithOutput extends Example {
        @Test
        void record(LangChain4jCapture capture, ScenarioOutput output) {
            output.submit(new Payload.Scalar(lookup(capture)));
        }
    }

    static class ChangedOutput extends Example {
        @Test
        void replay(LangChain4jReplay replay, ScenarioOutput output) {
            assertEquals("Customer 42", lookup(replay));
            output.submit(new Payload.Scalar("private changed answer"));
        }
    }

    static class Incomplete extends Example {
        @Test
        void omit(LangChain4jReplay replay) {}
    }

    static class ChangedPrompt extends Example {
        @Test
        void replay(LangChain4jReplay replay) {
            customer(
                    replay.model(SpanCaseExtensionTest::turn),
                    replay.tool(() -> LOOKUP),
                    "private replacement prompt");
        }
    }

    static class FailedTeardown extends RecordLookup {
        @AfterEach
        void cleanup() {
            fail("private teardown assertion");
        }
    }

    static class PrivateError extends Example {
        @Test
        void error(LangChain4jCapture capture) {
            var failure = new IllegalArgumentException("private source");
            failure.addSuppressed(new IllegalStateException("private suppressed"));
            throw failure;
        }
    }

    static class WrongStrategy extends Example {
        @Test
        void unsafe(LangChain4jCapture capture) {
            capture.tool((request, id) -> fail("must not execute"), LIVE, () -> LOOKUP);
        }
    }

    private ScenarioFailure launch(
            Class<? extends Example> example, SpanCaseExtension extension, boolean expectFailure) {
        Example.scenario = extension;
        reports.clear();
        var listener = new SummaryGeneratingListener();
        var request =
                LauncherDiscoveryRequestBuilder.request().selectors(selectClass(example)).build();
        try {
            LauncherFactory.create()
                    .execute(
                            request,
                            listener,
                            new TestExecutionListener() {
                                @Override
                                public void reportingEntryPublished(
                                        TestIdentifier test, ReportEntry entry) {
                                    reports.add(entry.getKeyValuePairs().toString());
                                }
                            });
        } finally {
            Example.scenario = null;
        }
        var summary = listener.getSummary();
        assertEquals(1, summary.getTestsStartedCount());
        assertFalse(reports.toString().contains("private"));
        assertFalse(reports.toString().contains("Customer 42"));
        if (!expectFailure) {
            assertEquals(
                    1, summary.getTestsSucceededCount(), () -> summary.getFailures().toString());
            return null;
        }
        assertEquals(1, summary.getTestsFailedCount());
        var error =
                assertInstanceOf(
                        ScenarioFailure.class, summary.getFailures().getFirst().getException());
        assertNull(error.getCause());
        assertEquals(0, error.getSuppressed().length);
        assertFalse(error.getMessage().contains("private"));
        return error;
    }

    private SpanCaseExtension record() {
        return SpanCaseExtension.record(
                store, "first", STUBBED, STUBBED, of(), LangChain4jCapture::new);
    }

    private SpanCaseExtension replay(Contracts rules) {
        return SpanCaseExtension.replay(store, "first", rules, LangChain4jReplay::new)
                .matching(RequestMatcher.DriftPolicy.FAIL, Normalization.NONE);
    }

    @Test
    void recordsASeparateCandidateThenReplaysTheApprovedBaselineTwice() {
        launch(RecordLookup.class, record(), false);
        assertFalse(Files.exists(root.resolve("lookup/baseline.json")));
        assertEquals(6, store.load("first").events().size());
        var rules =
                of(require("required", tool("lookup_customer")), atMost("turns", modelCalls(), 2));
        store.update("first", rules);
        var baseline = SpanCaseExtension.replayBaseline(store, rules, LangChain4jReplay::new);
        launch(ReplayLookup.class, baseline, false);
        launch(ReplayLookup.class, baseline, false);
        assertTrue(reports.getFirst().contains("model=RECORDED tool=RECORDED"));
        assertTrue(reports.getFirst().contains("MODEL_RESPONSE"));
        assertTrue(reports.getFirst().contains("non-streaming"));
        assertTrue(reports.toString().contains("spancase.recording=first"));
        assertTrue(reports.toString().contains("turns PASSED"));
    }

    @Test
    void successfulLookupStillViolatesAOneTurnBudget() {
        launch(RecordLookup.class, record(), false);
        var failure =
                launch(ReplayLookup.class, replay(of(atMost("turns", modelCalls(), 1))), true);
        var result = failure.contractResults().getFirst();
        assertEquals(FAILED, result.status());
        assertEquals(ContractResult.Code.TOO_MANY_CALLS, result.findings().getFirst().code());
        assertEquals(4L, result.findings().getFirst().sequence());
        assertTrue(failure.getMessage().contains("turns"));
        System.out.println("EXECUTION  PASS  Customer lookup completed");
        System.out.println("REPLAY     PASS  All six events verified offline");
        System.out.println(
                "CONTRACT   FAIL  Model invocation budget exceeded (allowed 1, observed 2)");
    }

    @Test
    void reportsEveryResultAndFailsForUnavailableEvidence() {
        launch(RecordLookup.class, record(), false);
        var rules =
                of(
                        noToolErrors("safe"),
                        output("answer", "true"),
                        noModelErrors("optional").skipped());
        var failure = launch(ReplayLookup.class, replay(rules), true);
        assertEquals(
                List.of(PASSED, NOT_EVALUATED, SKIPPED),
                failure.contractResults().stream().map(ContractResult::status).toList());
        assertTrue(failure.getMessage().contains("CONTRACT_EVIDENCE_UNAVAILABLE"));
        assertTrue(reports.toString().contains("MISSING_FINAL_OUTPUT"));
        assertTrue(reports.toString().contains("optional SKIPPED"));
    }

    @Test
    void checksCurrentOutputInsteadOfCopyingTheRecordedAnswer() {
        launch(WithOutput.class, record(), false);
        var rules = of(output("answer", "{\"const\":\"Customer 42\"}"));
        store.update("first", rules);
        var failure = launch(ChangedOutput.class, replay(rules), true);
        assertTrue(failure.getMessage().contains("OUTPUT_SCHEMA_VIOLATION"));
        assertFalse(failure.getMessage().contains("Customer 42"));
    }

    @Test
    void metadataOnlyHidesOutputAndStillCreatesOnlyACandidate() {
        store = new RecordingStore(root, "lookup");
        var managed =
                SpanCaseExtension.record(
                        store,
                        "first",
                        STUBBED,
                        STUBBED,
                        of(output("answer", "true")),
                        LangChain4jCapture::new);
        var failure = launch(WithOutput.class, managed, true);
        assertEquals(NOT_EVALUATED, failure.contractResults().getFirst().status());
        assertTrue(reports.getFirst().contains("capture=[]"));
        assertTrue(
                store.load("first").events().stream()
                        .allMatch(e -> e.payload().availability() == Payload.Availability.OMITTED));
        assertFalse(Files.exists(root.resolve("lookup/baseline.json")));
    }

    @Test
    void skipPolicyIsExplicit() {
        launch(RecordLookup.class, record(), false);
        var extension = replay(of(noModelErrors("optional").skipped()));
        launch(ReplayLookup.class, extension, false);
        assertTrue(reports.toString().contains("SKIPPED"));
        launch(ReplayLookup.class, extension.onSkip(SpanCaseExtension.SkipPolicy.FAIL), true);
    }

    @Test
    void preflightPreventsMissingFixtureAndBaselineFallback() {
        var failure = launch(ReplayLookup.class, replay(of()), true);
        assertTrue(failure.getMessage().contains("RECORDING_INCOMPLETE"));
        var baseline = SpanCaseExtension.replayBaseline(store, of(), LangChain4jReplay::new);
        assertTrue(
                launch(ReplayLookup.class, baseline, true)
                        .getMessage()
                        .contains("BASELINE_MISSING"));
        assertFalse(Files.exists(root.resolve("lookup")));
    }

    @Test
    void rejectedOrMissingInteractionsCannotPass() {
        launch(RecordLookup.class, record(), false);
        var mismatch = launch(SwallowedMismatch.class, replay(of()), true);
        assertTrue(mismatch.getMessage().contains("REPLAY_TOOL_MISMATCH"));
        assertTrue(
                launch(Incomplete.class, replay(of()), true)
                        .getMessage()
                        .contains("REPLAY_UNCONSUMED_INTERACTION"));
    }

    @Test
    void promptDriftWarnsByDefaultAndCanFailWithoutLeakingText() {
        launch(RecordLookup.class, record(), false);
        launch(
                ChangedPrompt.class,
                SpanCaseExtension.replay(store, "first", of(), LangChain4jReplay::new),
                false);
        assertTrue(reports.toString().contains("spancase.warning=MODEL_REQUEST_DRIFT"));
        var failure = launch(ChangedPrompt.class, replay(of()), true);
        assertTrue(failure.getMessage().contains("MODEL_REQUEST_DRIFT"));
    }

    @Test
    void protectsExceptionsAndRefusesUndeclaredLiveTools() {
        for (var example : List.of(PrivateError.class, WrongStrategy.class, FailedTeardown.class)) {
            assertTrue(
                    launch(example, record(), true)
                            .getMessage()
                            .contains("SCENARIO_EXECUTION_FAILED"));
            assertFalse(Files.exists(root.resolve("lookup")));
        }
    }
}
