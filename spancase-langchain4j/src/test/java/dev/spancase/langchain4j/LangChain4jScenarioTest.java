package dev.spancase.langchain4j;

import static dev.spancase.core.contract.ContractResult.Status.*;
import static dev.spancase.core.contract.Contracts.*;
import static dev.spancase.core.recording.CapturePolicy.Category.*;
import static dev.spancase.core.recording.StrategyException.Code.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.*;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.request.DefaultChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.tool.*;
import dev.spancase.core.contract.Contracts;
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.ExecutionEvent.Provenance;
import dev.spancase.core.recording.*;
import dev.spancase.core.recording.InteractionPlan.Model;
import dev.spancase.core.recording.InteractionPlan.Tool;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;

class LangChain4jScenarioTest {
    private static final Operation TURN = Operation.keyed("turn", "lookup");
    private static final Operation FIND = Operation.once("find");
    private static final UserMessage QUESTION = UserMessage.from("Find customer");
    private static final ToolExecutionRequest REQUEST =
            ToolExecutionRequest.builder()
                    .id("fixture-id")
                    .name("lookup")
                    .arguments("{\"id\":42}")
                    .build();
    private static final CapturePolicy FULL = policy(EnumSet.allOf(CapturePolicy.Category.class));
    @TempDir Path root;
    private int liveModels;
    private int liveTools;
    private int stubs;

    private static CapturePolicy policy(Set<CapturePolicy.Category> categories) {
        return new CapturePolicy(
                categories,
                Set.of(
                        "messages",
                        "role",
                        "content",
                        "message",
                        "toolCalls",
                        "arguments",
                        "name",
                        "callId",
                        "id",
                        "failureType",
                        "failureStage",
                        "temperature"),
                Map.of(),
                Set.of(),
                Map.of());
    }

    private RecordingStore store() {
        return new RecordingStore(root, "lookup", FULL);
    }

    private static ChatModel reply(ToolExecutionRequest call, Runnable invoked) {
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                invoked.run();
                return ChatResponse.builder().aiMessage(AiMessage.from(call)).build();
            }
        };
    }

    private ChatModel liveModel() {
        return reply(REQUEST.toBuilder().id("live-id").build(), () -> liveModels++);
    }

    private static final Contracts NO_LOOKUP = of(prohibit("no-lookup", tool("lookup")));

    @Test
    void verificationRejectsCaughtToolDenial() {
        var execution = InteractionPlan.live(Tool.DENY).open(store(), "current");
        var run = LangChain4jScenario.builder(execution).liveModel(liveModel()).build();
        var request = ask(run);
        var executor = run.tool(() -> FIND);
        assertThrows(StrategyException.class, () -> executor.execute(request, null));
        assertEquals(PASSED, NO_LOOKUP.evaluate(run.events()).getFirst().status());
        var failure = assertThrows(StrategyException.class, () -> execution.verify(run, NO_LOOKUP));
        assertEquals(TOOL_EXECUTION_DENIED, failure.code());
    }

    @Test
    void verificationFinishesTheRunAndIncludesCallsAfterASnapshot() {
        var execution = InteractionPlan.live().open(store(), "current");
        var run =
                LangChain4jScenario.builder(execution)
                        .liveModel(liveModel())
                        .stubbedTool((request, memory) -> "answer")
                        .build();
        var request = ask(run);
        var snapshot = run.events();
        run.tool(() -> FIND).execute(request, null);
        assertEquals(PASSED, NO_LOOKUP.evaluate(snapshot).getFirst().status());
        assertEquals(FAILED, execution.verify(run, NO_LOOKUP).getFirst().status());
        assertThrows(IllegalStateException.class, run::finish);
    }

    @Test
    void caughtParameterMergeFailureDoesNotQualifyAsLiveInvocation() {
        var delegate =
                new ChatModel() {
                    @Override
                    public ChatRequestParameters defaultRequestParameters() {
                        return new DefaultChatRequestParameters(
                                DefaultChatRequestParameters.builder()) {
                            @Override
                            public ChatRequestParameters overrideWith(
                                    ChatRequestParameters params) {
                                throw new IllegalArgumentException("merge failed");
                            }
                        };
                    }

                    @Override
                    public ChatResponse doChat(ChatRequest request) {
                        return fail("Unexpected model invocation");
                    }
                };
        var execution = InteractionPlan.live(Tool.DENY).open(store(), "current");
        var run = LangChain4jScenario.builder(execution).liveModel(delegate).build();
        assertThrows(IllegalArgumentException.class, () -> ask(run));
        assertEquals(2, run.events().size());
        var failure = assertThrows(StrategyException.class, () -> execution.verify(run, NO_LOOKUP));
        assertEquals(LIVE_MODEL_NOT_OBSERVED, failure.code());
    }

    @Test
    void explicitRetryQualifiesAndRetainsFailedSetupForContracts() {
        var execution = InteractionPlan.live(Tool.DENY).open(store(), "current");
        var run = LangChain4jScenario.builder(execution).liveModel(liveModel()).build();
        var attempts = new ArrayDeque<>(List.of(TURN, TURN.retry()));
        var model = run.model(attempts::remove);
        assertThrows(IllegalArgumentException.class, () -> model.chat(List.<ChatMessage>of()));
        assertEquals(0, liveModels);
        model.chat(QUESTION);
        assertEquals(1, liveModels);
        var results =
                execution.verify(
                        run, of(count("attempts", modelCalls(), 2, 2), noModelErrors("healthy")));
        assertEquals(PASSED, results.getFirst().status());
        assertEquals(FAILED, results.getLast().status());
        assertEquals(1L, results.getLast().findings().getFirst().sequence());
    }

    @Test
    void handledDelegateFailureWithHiddenMetadataIsEvaluatedByContracts() {
        var hidden =
                new CapturePolicy(
                        Set.of(),
                        Set.of(),
                        Map.of(),
                        Set.of(),
                        Map.of("hide", "OTHER|effective-v1"));
        var execution =
                InteractionPlan.live(Tool.DENY)
                        .open(new RecordingStore(root, "lookup", hidden), "current");
        var delegate =
                reply(
                        REQUEST,
                        () -> {
                            throw new IllegalStateException("provider failed");
                        });
        var run = LangChain4jScenario.builder(execution).liveModel(delegate).build();
        assertThrows(IllegalStateException.class, () -> ask(run));
        assertEquals(
                new ExecutionEvent.Model(null, null, null, true), run.events().getFirst().target());
        var results =
                execution.verify(
                        run, of(prohibit("no-lookup", tool("lookup")), noModelErrors("healthy")));
        assertEquals(PASSED, results.getFirst().status());
        assertEquals(FAILED, results.getLast().status());
    }

    private void record(CapturePolicy policy, boolean retry) {
        var capture = new LangChain4jCapture("lookup", "original", policy);
        capture.model(reply(REQUEST, () -> {}), Provenance.STUBBED, () -> TURN).chat(QUESTION);
        if (retry) {
            var failed =
                    capture.tool(
                            (request, memory) -> {
                                throw new IllegalStateException("private");
                            },
                            Provenance.STUBBED,
                            () -> FIND);
            assertThrows(IllegalStateException.class, () -> failed.execute(REQUEST, null));
        }
        capture.tool(
                        (request, memory) -> "fixture answer",
                        Provenance.STUBBED,
                        () -> retry ? FIND.retry() : FIND)
                .execute(REQUEST, null);
        capture.save(root, "one", ExecutionEvent.Outcome.SUCCEEDED, RecordingStore.Storage.INLINE);
    }

    private static ToolExecutionRequest ask(LangChain4jScenario scenario) {
        return scenario.model(() -> TURN)
                .chat(QUESTION)
                .aiMessage()
                .toolExecutionRequests()
                .getFirst();
    }

    static Stream<Arguments> combinations() {
        return Arrays.stream(Model.values())
                .flatMap(
                        model ->
                                Arrays.stream(Tool.values())
                                        .map(tool -> Arguments.of(model, tool)));
    }

    @ParameterizedTest
    @MethodSource("combinations")
    void dispatchesOnlyToExplicitlySelectedBoundaries(Model model, Tool tool) {
        InteractionPlan plan;
        if (model == Model.RECORDED || tool == Tool.RECORDED) {
            record(FULL, false);
            plan = InteractionPlan.fixture("one", model, tool);
        } else plan = InteractionPlan.live(tool);

        var builder = LangChain4jScenario.builder(plan.open(store(), "current"));
        if (model == Model.LIVE) builder.liveModel(liveModel());
        if (tool == Tool.LIVE)
            builder.liveTool(
                    (request, memory) -> {
                        liveTools++;
                        return "live";
                    });
        if (tool == Tool.STUBBED)
            builder.stubbedTool(
                    (request, memory) -> {
                        stubs++;
                        return "stub";
                    });
        var scenario = builder.build();
        var request = ask(scenario);
        assertEquals(model == Model.LIVE ? "live-id" : "fixture-id", request.id());
        var executor = scenario.tool(() -> FIND);
        if (tool == Tool.DENY) {
            var denied =
                    assertThrows(StrategyException.class, () -> executor.execute(request, null));
            assertEquals(TOOL_EXECUTION_DENIED, denied.code());
            assertFalse(denied.getMessage().contains("42"));
            assertThrows(StrategyException.class, () -> executor.executeWithContext(request, null));
            assertThrows(StrategyException.class, () -> ask(scenario));
            assertThrows(StrategyException.class, scenario::finish);
            assertEquals(2, scenario.events().size());
        } else {
            var expected =
                    switch (tool) {
                        case LIVE -> "live";
                        case STUBBED -> "stub";
                        case RECORDED -> "fixture answer";
                        case DENY -> throw new AssertionError();
                    };
            assertEquals(expected, executor.executeWithContext(request, null).resultText());
            var events = scenario.finish();
            assertEquals(
                    List.of(0L, 1L, 2L, 3L),
                    events.stream().map(ExecutionEvent::sequence).toList());
            assertEquals(
                    events.getFirst().invocation().id(), events.getLast().invocation().parentId());
            for (var event : events) {
                assertEquals("current", event.executionId());
                assertEquals(
                        event.sequence() < 2 ? model.name() : tool.name(),
                        event.provenance().name());
            }
            assertThrows(IllegalStateException.class, () -> ask(scenario));
        }
        assertEquals(model == Model.LIVE ? 1 : 0, liveModels);
        assertEquals(tool == Tool.LIVE ? 1 : 0, liveTools);
        assertEquals(tool == Tool.STUBBED ? 1 : 0, stubs);
    }

    @Test
    void configurationErrorsFailBeforeAnyDelegateRuns() {
        assertEquals(Tool.STUBBED, InteractionPlan.live().tool());
        assertThrows(IllegalArgumentException.class, () -> InteractionPlan.live(Tool.RECORDED));
        assertThrows(
                IllegalArgumentException.class,
                () -> InteractionPlan.baseline(Model.LIVE, Tool.STUBBED));
        var builder = LangChain4jScenario.builder(InteractionPlan.live().open(store(), "current"));
        assertEquals(
                MODEL_BINDING_MISMATCH,
                assertThrows(StrategyException.class, builder::build).code());
        builder.liveModel(liveModel());
        assertEquals(
                TOOL_BINDING_MISMATCH,
                assertThrows(StrategyException.class, builder::build).code());
        ToolExecutor real =
                (request, memory) -> {
                    liveTools++;
                    return "live";
                };
        assertThrows(StrategyException.class, () -> builder.liveTool(real));
        assertThrows(
                StrategyException.class,
                () ->
                        LangChain4jScenario.builder(
                                        InteractionPlan.live(Tool.DENY).open(store(), "run"))
                                .liveTool(real));
        record(FULL, false);
        var replay =
                LangChain4jScenario.builder(
                        InteractionPlan.fixture("one", Model.RECORDED, Tool.RECORDED)
                                .open(store(), "run"));
        assertThrows(StrategyException.class, () -> replay.liveModel(liveModel()));
        assertThrows(StrategyException.class, () -> replay.liveTool(real));
        assertEquals(0, liveModels);
        assertEquals(0, liveTools);
    }

    @Test
    void recordedToolsNeedNoRecordedModelPayloadsOrMatchingProviderAttempts() {
        record(policy(Set.of(TOOL_ARGUMENTS, TOOL_RESULT, FAILURE)), true);
        store().update("one", Contracts.of());
        var execution =
                InteractionPlan.baseline(Model.LIVE, Tool.RECORDED)
                        .open(
                                store(),
                                "current",
                                RequestMatcher.DriftPolicy.FAIL,
                                Normalization.NONE);
        var scenario = LangChain4jScenario.builder(execution).liveModel(liveModel()).build();
        scenario.model(() -> Operation.keyed("turn", "extra")).chat(QUESTION);
        var request = ask(scenario);
        assertThrows(
                IllegalStateException.class,
                () -> scenario.tool(() -> FIND).execute(request, null));
        assertEquals("fixture answer", scenario.tool(FIND::retry).execute(request, null));
        assertEquals(8, scenario.finish().size());
        assertTrue(scenario.warnings().isEmpty());
        assertEquals(2, liveModels);
    }

    @Test
    void recordedModelNeedsNoRecordedToolResultAndWaitsForStubOutput() {
        record(policy(Set.of(MODEL_REQUEST, MODEL_RESPONSE, TOOL_ARGUMENTS)), false);
        var plan = InteractionPlan.fixture("one", Model.RECORDED, Tool.STUBBED);
        var scenario =
                LangChain4jScenario.builder(plan.open(store(), "current"))
                        .stubbedTool(
                                new ToolExecutor() {
                                    @Override
                                    public String execute(
                                            ToolExecutionRequest request, Object memory) {
                                        return fail();
                                    }

                                    @Override
                                    public ToolExecutionResult executeWithContext(
                                            ToolExecutionRequest request,
                                            InvocationContext context) {
                                        return ToolExecutionResult.builder()
                                                .resultTextSupplier(() -> "later")
                                                .build();
                                    }
                                })
                        .build();
        var result = scenario.tool(() -> FIND).executeWithContext(ask(scenario), null);
        assertThrows(IllegalStateException.class, scenario::finish);
        assertEquals("later", result.resultText());
        assertEquals(4, scenario.finish().size());
    }

    @Test
    void preflightRejectsMissingRetryEvidenceBeforeLiveCalls() {
        record(policy(Set.of(TOOL_ARGUMENTS, TOOL_RESULT)), true);
        var plan = InteractionPlan.fixture("one", Model.LIVE, Tool.RECORDED);
        var failure =
                assertThrows(
                        RecordingException.class,
                        () ->
                                LangChain4jScenario.builder(plan.open(store(), "current"))
                                        .liveModel(liveModel())
                                        .build());
        assertEquals(RecordingException.Code.RECORDING_PAYLOAD_UNAVAILABLE, failure.code());
        assertEquals(4, failure.eventNumber());
        assertEquals(0, liveModels);
    }

    @Test
    void wrongLiveParentCannotConsumeARecordedToolBySequence() {
        record(FULL, false);
        var execution =
                InteractionPlan.fixture("one", Model.LIVE, Tool.RECORDED).open(store(), "current");
        var scenario = LangChain4jScenario.builder(execution).liveModel(liveModel()).build();
        var message = scenario.model(() -> Operation.keyed("turn", "other")).chat(QUESTION);
        var request = message.aiMessage().toolExecutionRequests().getFirst();
        var failure =
                assertThrows(
                        RequestMatcher.Failure.class,
                        () -> scenario.tool(() -> FIND).execute(request, null));
        assertEquals(RequestMatcher.Code.REPLAY_UNMATCHED_INTERACTION, failure.code());
        assertEquals(1, execution.replay().orElseThrow().unconsumed().size());
        assertThrows(IllegalStateException.class, () -> ask(scenario));
        assertEquals(1, liveModels);
    }

    @Test
    void liveToolWillNotExecuteAnAlteredRecordedRequest() {
        record(FULL, false);
        var execution =
                InteractionPlan.fixture("one", Model.RECORDED, Tool.LIVE).open(store(), "current");
        var scenario =
                LangChain4jScenario.builder(execution)
                        .liveTool(
                                (request, memory) -> {
                                    liveTools++;
                                    return "live";
                                })
                        .build();
        var request = ask(scenario);
        assertThrows(
                IllegalStateException.class,
                () ->
                        scenario.tool(() -> FIND)
                                .execute(
                                        request.toBuilder().arguments("{\"id\":43}").build(),
                                        null));
        assertThrows(
                IllegalStateException.class,
                () -> scenario.tool(() -> FIND).execute(request, null));
        assertEquals(0, liveTools);
    }

    @Test
    void aSecondScenarioCannotInheritConsumedOutcomes() {
        record(FULL, false);
        var plan = InteractionPlan.fixture("one", Model.RECORDED, Tool.RECORDED);
        var execution = plan.open(store(), "first");
        var builder = LangChain4jScenario.builder(execution);
        var another = LangChain4jScenario.builder(execution);
        var scenario = builder.build();
        assertEquals("fixture answer", scenario.tool(() -> FIND).execute(ask(scenario), null));
        assertEquals(4, scenario.finish().size());
        assertEquals(
                EXECUTION_ALREADY_BOUND,
                assertThrows(StrategyException.class, builder::build).code());
        assertEquals(
                EXECUTION_ALREADY_BOUND,
                assertThrows(StrategyException.class, another::build).code());
        var fresh = LangChain4jScenario.builder(plan.open(store(), "second")).build();
        assertEquals(
                RequestMatcher.Code.REPLAY_UNCONSUMED_INTERACTION,
                assertThrows(RequestMatcher.Failure.class, fresh::finish).code());
    }

    @Test
    void missingDelegatesDoNotClaimAnExecution() {
        var execution = InteractionPlan.live(Tool.DENY).open(store(), "current");
        var builder = LangChain4jScenario.builder(execution);
        assertEquals(
                MODEL_BINDING_MISMATCH,
                assertThrows(StrategyException.class, builder::build).code());
        var scenario = builder.liveModel(liveModel()).build();
        assertEquals(
                EXECUTION_ALREADY_BOUND,
                assertThrows(StrategyException.class, builder::build).code());
        assertEquals(
                MODEL_BINDING_MISMATCH,
                assertThrows(
                                StrategyException.class,
                                () -> scenario.model(ModelProvider.OPEN_AI, DEFAULTS, () -> TURN))
                        .code());
        assertEquals(0, liveModels);
    }

    @Test
    void duplicateLiveCallIdsCannotSelectAnOutcome() {
        record(FULL, false);
        var execution =
                InteractionPlan.fixture("one", Model.LIVE, Tool.RECORDED).open(store(), "current");
        var model =
                new ChatModel() {
                    @Override
                    public ChatResponse doChat(ChatRequest request) {
                        return ChatResponse.builder()
                                .aiMessage(
                                        AiMessage.from(
                                                REQUEST.toBuilder().name("different").build(),
                                                REQUEST))
                                .build();
                    }
                };
        var scenario = LangChain4jScenario.builder(execution).liveModel(model).build();
        ask(scenario);
        assertRejectedBeforeConsumption(execution, scenario, REQUEST);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void staleOrAlteredRequestCannotBorrowTheCurrentLiveParent(boolean reuseId) {
        record(FULL, false);
        var execution =
                InteractionPlan.fixture("one", Model.LIVE, Tool.RECORDED).open(store(), "current");
        var earlier = REQUEST.toBuilder().id("earlier").build();
        var current =
                REQUEST.toBuilder()
                        .id(reuseId ? "earlier" : "current")
                        .arguments("{\"id\":43}")
                        .build();
        var turns = new ArrayDeque<>(List.of(earlier, current));
        var model =
                new ChatModel() {
                    @Override
                    public ChatResponse doChat(ChatRequest request) {
                        return ChatResponse.builder()
                                .aiMessage(AiMessage.from(turns.remove()))
                                .build();
                    }
                };
        var scenario = LangChain4jScenario.builder(execution).liveModel(model).build();
        var stale =
                scenario.model(() -> Operation.keyed("turn", "earlier"))
                        .chat(QUESTION)
                        .aiMessage()
                        .toolExecutionRequests()
                        .getFirst();
        assertEquals(current, ask(scenario));
        assertRejectedBeforeConsumption(execution, scenario, stale);
    }

    private static void assertRejectedBeforeConsumption(
            InteractionPlan.Execution execution,
            LangChain4jScenario scenario,
            ToolExecutionRequest request) {
        var session = execution.replay().orElseThrow();
        var remaining = session.unconsumed();
        assertEquals(1, remaining.size());
        var failure =
                assertThrows(
                        StrategyException.class,
                        () -> scenario.tool(() -> FIND).executeWithContext(request, null));
        assertEquals(REPLAY_TOOL_ID_UNRESOLVED, failure.code());
        assertFalse(failure.getMessage().contains("42"));
        assertEquals(remaining, session.unconsumed());
        assertThrows(IllegalStateException.class, scenario::finish);
    }

    @Test
    void currentProviderIdAndCanonicalArgumentsCanDifferFromTheFixture() {
        record(FULL, false);
        var execution =
                InteractionPlan.fixture("one", Model.LIVE, Tool.RECORDED).open(store(), "current");
        var scenario = LangChain4jScenario.builder(execution).liveModel(liveModel()).build();
        var request = ask(scenario).toBuilder().arguments("{ \"id\" : 42.00 }").build();
        assertNotEquals(REQUEST.id(), request.id());
        assertEquals("fixture answer", scenario.tool(() -> FIND).execute(request, null));
        assertEquals(4, scenario.finish().size());
    }

    private static final ChatRequestParameters DEFAULTS =
            ChatRequestParameters.builder().temperature(0.3).build();

    private void recordProvider() {
        var capture = new LangChain4jCapture("lookup", "original", FULL);
        var provider =
                new ChatModel() {
                    @Override
                    public ModelProvider provider() {
                        return ModelProvider.OPEN_AI;
                    }

                    @Override
                    public ChatRequestParameters defaultRequestParameters() {
                        return DEFAULTS;
                    }

                    @Override
                    public ChatResponse doChat(ChatRequest request) {
                        return ChatResponse.builder().aiMessage(AiMessage.from("answer")).build();
                    }
                };
        capture.model(provider, Provenance.STUBBED, () -> TURN).chat(QUESTION);
        capture.save(root, "one", ExecutionEvent.Outcome.SUCCEEDED, RecordingStore.Storage.INLINE);
    }

    private LangChain4jScenario providerReplay(RequestMatcher.DriftPolicy drift) {
        var execution =
                InteractionPlan.fixture("one", Model.RECORDED, Tool.STUBBED)
                        .open(store(), "current", drift, Normalization.NONE);
        return LangChain4jScenario.builder(execution)
                .stubbedTool((request, memory) -> fail())
                .build();
    }

    @ParameterizedTest
    @EnumSource(
            value = RequestMatcher.DriftPolicy.class,
            names = {"FAIL", "WARN"})
    void mixedReplayUsesDeclaredProviderAndDefaults(RequestMatcher.DriftPolicy drift) {
        recordProvider();
        var scenario = providerReplay(drift);
        var model = scenario.model(ModelProvider.OPEN_AI, DEFAULTS, () -> TURN);
        assertEquals("answer", model.chat(QUESTION).aiMessage().text());
        assertTrue(scenario.warnings().isEmpty());
        assertEquals(2, scenario.finish().size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void strictMixedReplayDetectsChangesToEitherProviderOrDefaults(boolean changeProvider) {
        recordProvider();
        var scenario = providerReplay(RequestMatcher.DriftPolicy.FAIL);
        var model =
                scenario.model(
                        changeProvider ? ModelProvider.OTHER : ModelProvider.OPEN_AI,
                        changeProvider
                                ? DEFAULTS
                                : ChatRequestParameters.builder().temperature(0.7).build(),
                        () -> TURN);
        var failure = assertThrows(RequestMatcher.Failure.class, () -> model.chat(QUESTION));
        assertEquals(RequestMatcher.Code.MODEL_REQUEST_DRIFT, failure.code());
        assertTrue(scenario.events().isEmpty());
        assertThrows(IllegalStateException.class, scenario::finish);
    }
}
