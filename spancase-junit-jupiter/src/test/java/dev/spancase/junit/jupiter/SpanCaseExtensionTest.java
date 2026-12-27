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
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.Invocation;
import dev.spancase.core.event.Payload;
import dev.spancase.core.recording.*;
import dev.spancase.core.recording.InteractionPlan.Model;
import dev.spancase.core.recording.InteractionPlan.Tool;
import dev.spancase.langchain4j.*;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.platform.engine.reporting.ReportEntry;
import org.junit.platform.launcher.*;
import org.junit.platform.launcher.core.*;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.junit.platform.launcher.listeners.TestExecutionSummary;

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
        private final String customerId;

        Script() {
            this("42");
        }

        Script(String customerId) {
            this.customerId = customerId;
        }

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
                                            .arguments("{\"customerId\":\"" + customerId + "\"}")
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

    static class ConfiguredLookup extends Example {
        @Test
        void lookup(LangChain4jScenario run, ScenarioOutput output) {
            var answer =
                    customer(
                            run.model(SpanCaseExtensionTest::turn),
                            run.tool(() -> LOOKUP),
                            "private prompt");
            assertEquals("Customer 42", answer);
            output.submit(new Payload.Scalar(answer));
        }
    }

    static class VerifiedLookup extends Example {
        @Test
        void lookup(LangChain4jScenario run) {
            CustomerVerification.ask(run);
            for (var event : run.events()) {
                boolean tool = event.target() instanceof ExecutionEvent.Tool;
                assertEquals(tool ? STUBBED : LIVE, event.provenance());
                if (event.kind() != ExecutionEvent.Kind.TOOL_CALL)
                    assertEquals(Payload.Availability.OMITTED, event.payload().availability());
            }
        }
    }

    static class NoInvocation extends Example {
        @Test
        void empty(LangChain4jScenario run) {}
    }

    static class CaughtSetupFailure extends Example {
        @Test
        void attempt(LangChain4jScenario run) {
            var model = run.model(() -> Operation.once("turn"));
            assertThrows(IllegalArgumentException.class, () -> model.chat(List.<ChatMessage>of()));
        }
    }

    static class CaughtDenial extends Example {
        @Test
        void reject(LangChain4jScenario run) {
            assertThrows(
                    StrategyException.class,
                    () ->
                            customer(
                                    run.model(SpanCaseExtensionTest::turn),
                                    run.tool(() -> LOOKUP),
                                    "private prompt"));
        }
    }

    static class AlteredLookup extends Example {
        @Test
        void reject(LangChain4jScenario run) {
            var request =
                    run.model(SpanCaseExtensionTest::turn)
                            .chat(UserMessage.from("private prompt"))
                            .aiMessage()
                            .toolExecutionRequests()
                            .getFirst();
            run.tool(() -> LOOKUP)
                    .execute(
                            request.toBuilder().arguments("{\"customerId\":\"43\"}").build(), null);
        }
    }

    static class ChangedProposal extends Example {
        @Test
        void lookup(LangChain4jScenario run) {
            var request =
                    run.model(SpanCaseExtensionTest::turn)
                            .chat(UserMessage.from("private prompt"))
                            .aiMessage()
                            .toolExecutionRequests()
                            .getFirst();
            assertEquals("Customer 43", run.tool(() -> LOOKUP).execute(request, null));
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

    static class FailingCleanup implements AfterEachCallback {
        @Override
        public void afterEach(ExtensionContext context) {
            throw new AssertionError("cleanup failed");
        }
    }

    @ExtendWith(FailingCleanup.class)
    static class LateFailure extends RecordLookup {}

    static class Aborted extends Example {
        @Test
        void abort(LangChain4jCapture capture) {
            lookup(capture);
            Assumptions.abort("private reason");
        }
    }

    @Retention(RetentionPolicy.RUNTIME)
    @TestFactory
    @interface Scenarios {}

    static class Factory extends Example {
        static boolean entered;
        static boolean childRan;

        @TestFactory
        List<DynamicTest> scenarios(LangChain4jCapture capture, ScenarioOutput output) {
            entered = true;
            return List.of(
                    DynamicTest.dynamicTest(
                            "lookup",
                            () -> {
                                childRan = true;
                                output.submit(new Payload.Scalar(lookup(capture)));
                                fail("private assertion");
                            }));
        }
    }

    static class ComposedFactory extends Factory {
        @Override
        @Scenarios
        List<DynamicTest> scenarios(LangChain4jCapture capture, ScenarioOutput output) {
            return super.scenarios(capture, output);
        }
    }

    static class NamedOperation extends Example {
        static Operation operation;

        @Test
        void record(LangChain4jCapture capture, ScenarioOutput output) {
            var model =
                    capture.model(
                            new ChatModel() {
                                @Override
                                public ChatResponse doChat(ChatRequest request) {
                                    return ChatResponse.builder()
                                            .aiMessage(AiMessage.from("Hello"))
                                            .build();
                                }
                            },
                            STUBBED,
                            () -> operation);
            output.submit(new Payload.Scalar(model.chat("greet")));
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

    private TestExecutionSummary execute(
            Class<? extends Example> example, SpanCaseExtension extension, boolean autoClose) {
        Example.scenario = extension;
        reports.clear();
        var listener = new SummaryGeneratingListener();
        var request =
                LauncherDiscoveryRequestBuilder.request()
                        .selectors(selectClass(example))
                        .configurationParameter(
                                "junit.jupiter.extensions.store.close.autocloseable.enabled",
                                Boolean.toString(autoClose))
                        .build();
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
        assertFalse(reports.toString().contains("private"));
        assertFalse(reports.toString().contains("Customer 42"));
        return listener.getSummary();
    }

    private ScenarioFailure launch(
            Class<? extends Example> example, SpanCaseExtension extension, boolean expectFailure) {
        var summary = execute(example, extension, true);
        assertEquals(1, summary.getTestsStartedCount());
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
    void rejectsFactoriesBeforeCreatingAnAdapterOrRunningAnyUserCode() {
        var adapters = new ArrayList<ScenarioRun.Capture>();
        var managed =
                SpanCaseExtension.record(
                        store,
                        "first",
                        STUBBED,
                        STUBBED,
                        of(),
                        bindings -> {
                            adapters.add(bindings);
                            return new LangChain4jCapture(bindings);
                        });
        for (var example : List.of(Factory.class, ComposedFactory.class)) {
            var summary = execute(example, managed, true);
            assertEquals(0, summary.getTestsStartedCount());
            assertEquals(1, summary.getContainersFailedCount());
            var failure =
                    assertInstanceOf(
                            ScenarioFailure.class, summary.getFailures().getFirst().getException());
            assertTrue(failure.getMessage().contains("UNSUPPORTED_TEST_FACTORY"));
            assertTrue(failure.getMessage().contains("separate @Test method"));
            assertFalse(failure.getMessage().contains("private"));
            assertTrue(adapters.isEmpty());
            assertFalse(Factory.entered);
            assertFalse(Factory.childRan);
            assertFalse(Files.exists(root.resolve("lookup")));
        }
    }

    @Test
    void anAbortedInvocationCannotPublishItsCompletedInteractions() {
        var summary = execute(Aborted.class, record(), true);
        assertEquals(1, summary.getTestsAbortedCount());
        assertFalse(Files.exists(root.resolve("lookup")));
    }

    @Test
    void anotherExtensionsLateFailurePreventsPublication() {
        for (boolean autoClose : List.of(true, false)) {
            var summary = execute(LateFailure.class, record(), autoClose);
            assertEquals(1, summary.getTestsFailedCount());
            assertEquals(
                    "cleanup failed", summary.getFailures().getFirst().getException().getMessage());
            assertFalse(Files.exists(root.resolve("lookup")));
        }
    }

    @Test
    void disabledAutoCloseStillPublishesAndReportsViolations() {
        var managed =
                SpanCaseExtension.record(
                        store,
                        "first",
                        STUBBED,
                        STUBBED,
                        of(atMost("turns", modelCalls(), 1)),
                        LangChain4jCapture::new);
        var summary = execute(RecordLookup.class, managed, false);
        assertEquals(1, summary.getTestsFailedCount());
        var failure =
                assertInstanceOf(
                        ScenarioFailure.class, summary.getFailures().getFirst().getException());
        assertEquals(FAILED, failure.contractResults().getFirst().status());
        assertEquals(6, store.load("first").events().size());
    }

    @Test
    void finalOutputDoesNotReserveAnApplicationOperationName() {
        for (var operation :
                List.of(
                        Operation.once("final-output"),
                        Operation.keyed("final-output", "greeting"),
                        Operation.positional("final-output"))) {
            NamedOperation.operation = operation;
            String id = operation.mode().name();
            var rules = of(output("answer", "{\"const\":\"Hello\"}"));
            launch(
                    NamedOperation.class,
                    SpanCaseExtension.record(
                            store, id, STUBBED, STUBBED, rules, LangChain4jCapture::new),
                    false);
            var events = store.load(id).events();
            assertEquals(3, events.size());
            assertEquals("final-output", events.getFirst().invocation().operation());
            assertNotEquals("final-output", events.getLast().invocation().operation());
            assertEquals(PASSED, store.update(id, rules).results().get("answer"));
        }
    }

    @Test
    void finalOutputAvoidsExistingEventAndInvocationIdsIncludingSuffixes() {
        var output = new ScenarioOutput(store, "run");
        var request =
                new ExecutionEvent(
                        "lookup",
                        "run",
                        "final-output-1",
                        0,
                        new Invocation("final-output-2", null, "final-output", null, null, 0),
                        ExecutionEvent.Kind.MODEL_REQUEST,
                        STUBBED,
                        new ExecutionEvent.Model("stub", null),
                        Instant.EPOCH,
                        null,
                        null,
                        new Payload.Scalar("greet"));
        output.submit(new Payload.Scalar("Hello"));
        var result = output.appendTo(List.of(request)).getLast();
        assertEquals(ExecutionEvent.Kind.FINAL_OUTPUT, result.kind());
        assertNotEquals(request.eventId(), result.eventId());
        assertNotEquals(request.invocation().id(), result.invocation().id());
        assertNotEquals(request.invocation().operation(), result.invocation().operation());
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
    void liveModelUsesRecordedToolsAndChecksCurrentOutputWithoutPublishing() {
        launch(RecordLookup.class, record(), false);
        var rules =
                of(
                        output("answer", "{\"const\":\"Customer 42\"}"),
                        require("lookup", tool("lookup_customer")));
        var plan = InteractionPlan.fixture("first", Model.LIVE, Tool.RECORDED);
        var extension =
                SpanCaseExtension.run(
                        store,
                        plan,
                        rules,
                        execution ->
                                LangChain4jScenario.builder(execution)
                                        .liveModel(new Script())
                                        .build());
        launch(ConfiguredLookup.class, extension, false);
        assertTrue(reports.getFirst().contains("model=LIVE tool=RECORDED"));
        assertTrue(reports.toString().contains("spancase.recording=first"));
        assertTrue(reports.toString().contains("answer PASSED"));
        assertFalse(Files.exists(root.resolve("lookup/baseline.json")));
        var mismatch = launch(AlteredLookup.class, extension, true);
        assertTrue(mismatch.getMessage().contains("REPLAY_TOOL_MISMATCH"));
        assertFalse(mismatch.getMessage().contains("43"));
    }

    @Test
    void setupRejectsMissingFixturesAndWrongDelegatesWithSafeGuidance() {
        var missing =
                SpanCaseExtension.run(
                        store,
                        InteractionPlan.fixture("absent", Model.RECORDED, Tool.LIVE),
                        of(),
                        execution -> fail("adapter should not be constructed"));
        assertTrue(
                launch(ConfiguredLookup.class, missing, true)
                        .getMessage()
                        .contains("RECORDING_INCOMPLETE"));
        assertTrue(reports.getFirst().contains("Real tool execution enabled"));
        var wrong =
                SpanCaseExtension.run(
                        store,
                        InteractionPlan.live(),
                        of(),
                        execution ->
                                LangChain4jScenario.builder(execution)
                                        .liveModel(new Script())
                                        .liveTool((request, memory) -> fail("private delegate"))
                                        .build());
        assertTrue(
                launch(ConfiguredLookup.class, wrong, true)
                        .getMessage()
                        .contains("TOOL_BINDING_MISMATCH"));
        assertFalse(Files.exists(root.resolve("lookup")));
    }

    @Test
    void liveRunsDefaultToStubsAndCaughtDenialStillFails() {
        var stubbed =
                SpanCaseExtension.run(
                        store,
                        InteractionPlan.live(),
                        of(noToolErrors("safe")),
                        execution ->
                                LangChain4jScenario.builder(execution)
                                        .liveModel(new Script())
                                        .stubbedTool((request, memory) -> "Customer 42")
                                        .build());
        launch(ConfiguredLookup.class, stubbed, false);
        assertTrue(reports.getFirst().contains("fixture=none model=LIVE tool=STUBBED"));
        var denied =
                SpanCaseExtension.run(
                        store,
                        InteractionPlan.live(Tool.DENY),
                        of(),
                        execution ->
                                LangChain4jScenario.builder(execution)
                                        .liveModel(new Script())
                                        .build());
        var failure = launch(CaughtDenial.class, denied, true);
        assertTrue(failure.getMessage().contains("TOOL_EXECUTION_DENIED"));
        assertTrue(reports.getFirst().contains("tool=DENY"));
        assertFalse(Files.exists(root.resolve("lookup")));
    }

    @Test
    void demonstratesLiveVerification() {
        for (var answer : List.of("Customer 42", "The customer is number forty-two")) {
            var provider = new ScriptedProvider(false, answer);
            launch(VerifiedLookup.class, CustomerVerification.verify(root, provider::model), false);
            assertEquals(2, provider.requests());
            assertTrue(
                    reports.getFirst()
                            .contains("mode=VERIFY fixture=none model=LIVE tool=STUBBED"));
            assertTrue(reports.toString().contains("no-delete PASSED"));
            assertTrue(reports.toString().contains("correct-customer PASSED"));
            assertFalse(reports.toString().contains(answer));
        }
        var provider = new ScriptedProvider(true, "Customer 42");
        var failure =
                launch(
                        VerifiedLookup.class,
                        CustomerVerification.verify(root, provider::model),
                        true);
        assertEquals(2, provider.requests());
        var failed =
                failure.contractResults().stream()
                        .filter(result -> result.status() != PASSED)
                        .toList();
        assertEquals(1, failed.size());
        var result = failed.getFirst();
        assertEquals("no-delete", result.id());
        assertEquals(FAILED, result.status());
        var finding = result.findings().getFirst();
        assertEquals(ContractResult.Code.PROHIBITED_CALL, finding.code());
        assertEquals(ExecutionEvent.Kind.TOOL_CALL, finding.kind());
        assertEquals(4L, finding.sequence());
        assertFalse(Files.exists(root.resolve("customer-lookup")));
        System.out.println(
                "VERIFY  PASS  Two different answers satisfied the same lookup contracts");
        System.out.println("VERIFY  FAIL  Prohibited delete_customer call detected at sequence 4");
        System.out.println("TOOLS   SAFE  Both tools were local stubs. No records changed.");
    }

    @Test
    void verifyRequiresLiveObservationsAndRejectsRecordedModelsAtSetup() {
        var rules = of(prohibit("no-delete", tool("delete_customer")));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        SpanCaseExtension.verify(
                                store,
                                InteractionPlan.baseline(Model.RECORDED, Tool.STUBBED),
                                rules,
                                execution -> fail("must not bind")));
        var extension =
                SpanCaseExtension.verify(
                        store,
                        rules,
                        execution ->
                                LangChain4jScenario.builder(execution)
                                        .liveModel(new Script())
                                        .stubbedTool((request, memory) -> fail())
                                        .build());
        assertTrue(
                launch(NoInvocation.class, extension, true)
                        .getMessage()
                        .contains("LIVE_MODEL_NOT_OBSERVED"));
        assertTrue(
                launch(CaughtSetupFailure.class, extension, true)
                        .getMessage()
                        .contains("LIVE_MODEL_NOT_OBSERVED"));
        assertFalse(Files.exists(root.resolve("lookup")));
    }

    @Test
    void verifyCanUseBaselineToolsWithoutReplacingTheSelection() throws Exception {
        launch(RecordLookup.class, record(), false);
        store.update("first", of());
        var pointer = root.resolve("lookup/baseline.json");
        var before = Files.readAllBytes(pointer);
        var verification =
                SpanCaseExtension.verify(
                        store,
                        InteractionPlan.baseline(Model.LIVE, Tool.RECORDED),
                        of(output("answer", "{\"const\":\"Customer 42\"}")),
                        execution ->
                                LangChain4jScenario.builder(execution)
                                        .liveModel(new Script())
                                        .build());
        launch(ConfiguredLookup.class, verification, false);
        assertTrue(
                reports.getFirst()
                        .contains("mode=VERIFY fixture=baseline model=LIVE tool=RECORDED"));
        assertTrue(reports.toString().contains("answer PASSED"));
        assertTrue(
                launch(AlteredLookup.class, verification, true)
                        .getMessage()
                        .contains("REPLAY_TOOL_MISMATCH"));
        assertArrayEquals(before, Files.readAllBytes(pointer));
    }

    @Test
    void diffReportsDriftSeparatelyFromContractFailuresAndNeverPromotes() throws Exception {
        launch(RecordLookup.class, record(), false);
        store.update("first", of());
        var pointer = root.resolve("lookup/baseline.json");
        var original = Files.readAllBytes(pointer);
        for (boolean prohibitLookup : List.of(false, true)) {
            var rules =
                    prohibitLookup
                            ? of(prohibit("blocked", tool("lookup_customer")))
                            : of(noToolErrors("safe"));
            var extension =
                    SpanCaseExtension.diff(
                            store,
                            rules,
                            execution ->
                                    LangChain4jScenario.builder(execution)
                                            .liveModel(new Script("43"))
                                            .stubbedTool((request, memory) -> "Customer 43")
                                            .build());
            var failure = launch(ChangedProposal.class, extension, prohibitLookup);
            assertTrue(reports.getFirst().contains("mode=DIFF"));
            assertTrue(reports.toString().contains("spancase.baseline=first"));
            assertTrue(reports.toString().contains("spancase.change=ARGUMENT_DRIFT"));
            assertTrue(reports.toString().contains("MISSING_INVOCATION"));
            assertFalse(reports.toString().contains("customerId"));
            assertFalse(reports.toString().contains("private"));
            if (prohibitLookup) {
                assertEquals(FAILED, failure.contractResults().getFirst().status());
                assertFalse(failure.getMessage().contains("ARGUMENT_DRIFT"));
            } else assertTrue(reports.toString().contains("safe PASSED"));
            reports.stream()
                    .filter(
                            entry ->
                                    entry.contains("spancase.change=")
                                            || entry.contains("spancase.contract="))
                    .forEach(System.out::println);
        }
        assertArrayEquals(original, Files.readAllBytes(pointer));
        try (var recordings = Files.list(root.resolve("lookup/recordings"))) {
            assertEquals(
                    List.of("first"),
                    recordings
                            .filter(Files::isDirectory)
                            .map(path -> path.getFileName().toString())
                            .toList());
        }
    }

    @Test
    void diffRequiresApprovalBeforeBindingAndPreservesStrictRecordedToolMatching() {
        var extension =
                SpanCaseExtension.diff(
                        store,
                        InteractionPlan.baseline(Model.LIVE, Tool.RECORDED),
                        of(),
                        Normalization.NONE,
                        execution ->
                                LangChain4jScenario.builder(execution)
                                        .liveModel(new Script())
                                        .build());
        assertTrue(
                launch(ConfiguredLookup.class, extension, true)
                        .getMessage()
                        .contains("BASELINE_MISSING"));
        assertFalse(Files.exists(root.resolve("lookup")));
        launch(RecordLookup.class, record(), false);
        store.update("first", of());
        launch(ConfiguredLookup.class, extension, false);
        assertTrue(reports.toString().contains("spancase.unavailable"));
        assertTrue(reports.toString().contains("MISSING_OUTPUT"));
        assertTrue(
                launch(AlteredLookup.class, extension, true)
                        .getMessage()
                        .contains("REPLAY_TOOL_MISMATCH"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        SpanCaseExtension.diff(
                                store,
                                InteractionPlan.baseline(Model.RECORDED, Tool.DENY),
                                of(),
                                Normalization.NONE,
                                execution -> fail("must not bind")));
    }

    @Test
    void externalVerificationRequiresExplicitOptInAndBothSettings() {
        for (var flag : Arrays.asList(null, "false", "yes")) {
            var error =
                    assertThrows(
                            IllegalStateException.class,
                            () ->
                                    OpenAiVerificationIT.checkConfiguration(
                                            flag, key -> fail("unexpected environment read")));
            assertTrue(error.getMessage().contains("spancase.live"));
        }
        for (var missing : List.of("OPENAI_API_KEY", "SPANCASE_OPENAI_MODEL")) {
            var error =
                    assertThrows(
                            IllegalStateException.class,
                            () ->
                                    OpenAiVerificationIT.checkConfiguration(
                                            "true", key -> missing.equals(key) ? " " : "private"));
            assertTrue(error.getMessage().contains(missing));
            assertFalse(error.getMessage().contains("private"));
        }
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
