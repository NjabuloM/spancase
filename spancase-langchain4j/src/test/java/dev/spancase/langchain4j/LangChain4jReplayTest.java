package dev.spancase.langchain4j;

import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.event.ExecutionEvent.Outcome.*;
import static dev.spancase.core.event.ExecutionEvent.Provenance.*;
import static dev.spancase.core.recording.RecordingStore.Storage.*;
import static dev.spancase.core.recording.RequestMatcher.Code.*;
import static dev.spancase.core.recording.RequestMatcher.DriftPolicy.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.*;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.*;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.service.tool.ToolExecutionResult;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.spancase.core.event.*;
import dev.spancase.core.event.ExecutionEvent.*;
import dev.spancase.core.event.Payload.*;
import dev.spancase.core.recording.*;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class LangChain4jReplayTest {
    private static final Set<String> KEYS =
            Set.of(
                    "messages",
                    "message",
                    "role",
                    "content",
                    "toolCalls",
                    "callId",
                    "arguments",
                    "name",
                    "id",
                    "stamp",
                    "failureType",
                    "failureStage",
                    "modelName",
                    "finishReason",
                    "temperature",
                    "items");
    private static final CapturePolicy FULL = policy(EnumSet.allOf(CapturePolicy.Category.class));
    private static final Operation PLAN = Operation.once("plan");
    private static final Operation FIND = Operation.once("find");
    private static final ChatRequest QUESTION =
            ChatRequest.builder().messages(UserMessage.from("question")).build();
    private static final ToolExecutionRequest CALL = call("recorded-id", "{\"id\":1,\"stamp\":7}");
    @TempDir Path root;

    private static CapturePolicy policy(Set<CapturePolicy.Category> enabled) {
        return new CapturePolicy(enabled, KEYS, Map.of(), Set.of(), Map.of());
    }

    private static ToolExecutionRequest call(String id, String arguments) {
        return ToolExecutionRequest.builder().id(id).name("lookup").arguments(arguments).build();
    }

    private RecordingStore store() {
        return new RecordingStore(root, "demo", FULL);
    }

    private static ChatModel scripted(ChatRequestParameters defaults) {
        return new ChatModel() {
            @Override
            public ChatRequestParameters defaultRequestParameters() {
                return defaults;
            }

            @Override
            public ChatResponse doChat(ChatRequest request) {
                return ChatResponse.builder().aiMessage(AiMessage.from(CALL)).build();
            }
        };
    }

    private void recordLazyFailure(boolean retry) {
        var capture = new LangChain4jCapture("demo", "original", FULL);
        capture.model(scripted(DefaultChatRequestParameters.EMPTY), STUBBED, () -> PLAN)
                .chat(QUESTION);
        var tool =
                new ToolExecutor() {
                    @Override
                    public String execute(ToolExecutionRequest request, Object id) {
                        return fail("unexpected string execution");
                    }

                    @Override
                    public ToolExecutionResult executeWithContext(
                            ToolExecutionRequest request, InvocationContext context) {
                        return ToolExecutionResult.builder()
                                .resultTextSupplier(
                                        () -> {
                                            throw new IllegalStateException("private read failure");
                                        })
                                .build();
                    }
                };
        var result = capture.tool(tool, STUBBED, () -> FIND).executeWithContext(CALL, null);
        assertThrows(IllegalStateException.class, result::resultContents);
        if (retry)
            capture.tool((request, id) -> "recovered", STUBBED, FIND::retry).execute(CALL, null);
        capture.save(root, "one", retry ? SUCCEEDED : FAILED, EXTERNAL);
    }

    @Test
    void preservesLazyToolFailureUntilFirstReadAndThenPermitsRetry() {
        recordLazyFailure(true);
        var replay = new LangChain4jReplay(store(), "one", "offline");
        replay.model(() -> PLAN).chat(QUESTION);
        var result = replay.tool(() -> FIND).executeWithContext(CALL, null);
        assertEquals(TOOL_CALL, replay.events().getLast().kind());
        for (int i = 0; i < 2; i++) {
            var failure = assertThrows(IllegalStateException.class, result::resultContents);
            assertNull(failure.getMessage());
            assertEquals(4, replay.events().size());
            assertEquals(TOOL_ERROR, replay.events().getLast().kind());
        }
        assertEquals("recovered", replay.tool(FIND::retry).execute(CALL, null));
        replay.verifyComplete();
    }

    @Test
    void unreadFailureCannotPassVerification() {
        recordLazyFailure(false);
        var replay = new LangChain4jReplay(store(), "one", "offline");
        replay.model(() -> PLAN).chat(QUESTION);
        replay.tool(() -> FIND).executeWithContext(CALL, null);
        var failure = assertThrows(IllegalStateException.class, replay::verifyComplete);
        assertTrue(failure.getMessage().contains("pending"));
    }

    @Test
    void stringExecutorCannotConsumeADeferredFailure() {
        recordLazyFailure(false);
        var replay = new LangChain4jReplay(store(), "one", "offline");
        replay.model(() -> PLAN).chat(QUESTION);
        var failure =
                assertThrows(
                        IllegalStateException.class,
                        () -> replay.tool(() -> FIND).execute(CALL, null));
        assertEquals("REPLAY_RESULT_READ_REQUIRES_CONTEXT sequence=3", failure.getMessage());
        assertEquals(1, replay.unconsumed().size());
        assertEquals(2, replay.events().size());
        assertThrows(IllegalStateException.class, replay::verifyComplete);
    }

    private static ChatRequestParameters failFirstMerge(AtomicInteger attempts) {
        return new DefaultChatRequestParameters(DefaultChatRequestParameters.builder()) {
            @Override
            public ChatRequestParameters overrideWith(ChatRequestParameters params) {
                if (attempts.getAndIncrement() == 0)
                    throw new IllegalArgumentException("merge failed");
                return ChatRequestParameters.builder().modelName("small").build();
            }
        };
    }

    private static void failSetup(ChatModel model, boolean merge) {
        assertThrows(
                IllegalArgumentException.class,
                () -> {
                    if (merge) model.chat(QUESTION);
                    else model.chat(List.<ChatMessage>of());
                });
    }

    private Operation recordSetupFailureAndRetry(boolean merge) {
        var capture = new LangChain4jCapture("demo", "original", FULL);
        var defaults =
                merge ? failFirstMerge(new AtomicInteger()) : DefaultChatRequestParameters.EMPTY;
        var plan = Operation.positional("turn");
        var original = new ArrayDeque<>(List.of(plan, plan.retry()));
        var live = capture.model(scripted(defaults), STUBBED, original::remove);
        failSetup(live, merge);
        live.chat(QUESTION);
        capture.save(root, "one", SUCCEEDED, INLINE);
        return plan;
    }

    @ParameterizedTest
    @EnumSource(
            value = RequestMatcher.DriftPolicy.class,
            names = {"WARN", "IGNORE"})
    void successfulSetupCannotConsumeRecordedSetupFailure(RequestMatcher.DriftPolicy drift) {
        var plan = recordSetupFailureAndRetry(false);
        var replay = new LangChain4jReplay(store(), "one", "offline", drift, Normalization.NONE);
        var model = replay.model(() -> plan);
        var failure = assertThrows(IllegalStateException.class, () -> model.chat(QUESTION));
        assertEquals("REPLAY_MODEL_SETUP_MISMATCH sequence=1", failure.getMessage());
        assertTrue(replay.events().isEmpty());
        assertTrue(replay.warnings().isEmpty());
        assertEquals(REPLAY_UNCONSUMED_INTERACTION, replay.unconsumed().getFirst().code());
        assertThrows(IllegalStateException.class, replay::verifyComplete);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void replaysModelSetupFailureAndSuccessfulRetry(boolean merge) {
        var plan = recordSetupFailureAndRetry(merge);
        var replay = new LangChain4jReplay(store(), "one", "offline");
        var merges = new AtomicInteger();
        var steps = new ArrayDeque<>(List.of(plan, plan.retry()));
        var model =
                replay.model(
                        ModelProvider.OTHER,
                        merge ? failFirstMerge(merges) : DefaultChatRequestParameters.EMPTY,
                        steps::remove);
        failSetup(model, merge);
        assertEquals(2, replay.events().size());
        assertEquals(CALL, model.chat(QUESTION).aiMessage().toolExecutionRequests().getFirst());
        assertEquals(merge ? 2 : 0, merges.get());
        assertEquals(
                List.of(MODEL_REQUEST, MODEL_ERROR, MODEL_REQUEST, MODEL_RESPONSE),
                replay.events().stream().map(ExecutionEvent::kind).toList());
        assertEquals(
                replay.events().getFirst().invocation().id(),
                replay.events().getLast().invocation().id());
        assertEquals(1, replay.events().getLast().invocation().attempt());
        assertTrue(steps.isEmpty());
        replay.verifyComplete();
    }

    @Test
    void setupFailureCannotConsumeASuccessfulResponse() {
        record(false, FULL);
        var replay = new LangChain4jReplay(store(), "one", "offline");
        failSetup(replay.model(() -> PLAN), false);
        assertTrue(replay.events().isEmpty());
        assertTrue(replay.warnings().isEmpty());
        assertEquals(2, replay.unconsumed().size());
        assertThrows(IllegalStateException.class, replay::verifyComplete);
    }

    @Test
    void unexpectedModelSetupFailureInvalidatesReplay() {
        record(false, FULL);
        var replay = new LangChain4jReplay(store(), "one", "offline");
        replay.model(() -> PLAN).chat(QUESTION);
        replay.tool(() -> FIND).execute(CALL, null);
        assertTrue(replay.unconsumed().isEmpty());
        failSetup(replay.model(() -> Operation.once("extra")), false);
        assertThrows(IllegalStateException.class, replay::verifyComplete);
    }

    private void record(boolean retry, CapturePolicy policy) {
        var capture = new LangChain4jCapture("demo", "original", policy);
        var attempts = new AtomicInteger();
        var delegate =
                new ChatModel() {
                    @Override
                    public ChatResponse doChat(ChatRequest request) {
                        if (retry && attempts.getAndIncrement() == 0)
                            throw new IllegalArgumentException("private failure");
                        return ChatResponse.builder()
                                .aiMessage(AiMessage.from(CALL))
                                .modelName("small")
                                .finishReason(FinishReason.TOOL_EXECUTION)
                                .build();
                    }
                };
        if (retry)
            assertThrows(
                    IllegalArgumentException.class,
                    () -> capture.model(delegate, STUBBED, () -> PLAN).chat(QUESTION));
        capture.model(delegate, STUBBED, () -> retry ? PLAN.retry() : PLAN).chat(QUESTION);
        if (retry)
            assertThrows(
                    IllegalStateException.class,
                    () ->
                            capture.tool(
                                            (call, id) -> {
                                                throw new IllegalStateException("private failure");
                                            },
                                            STUBBED,
                                            () -> FIND)
                                    .execute(CALL, null));
        capture.tool(
                        (call, id) -> "{\"items\":[true,null,1.5]}",
                        STUBBED,
                        () -> retry ? FIND.retry() : FIND)
                .execute(CALL, null);
        capture.save(root, "one", SUCCEEDED, EXTERNAL);
    }

    @Test
    void reproducesGroupedExceptionsAndThenReturnsRecordedValues() {
        record(true, FULL);
        var replay = new LangChain4jReplay(store(), "one", "offline");
        var failure =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> replay.model(() -> PLAN).chat(QUESTION));
        assertNull(failure.getMessage());
        var answer = replay.model(PLAN::retry).chat(QUESTION);
        assertEquals("small", answer.modelName());
        assertEquals(FinishReason.TOOL_EXECUTION, answer.finishReason());
        var request = answer.aiMessage().toolExecutionRequests().getFirst();
        assertEquals("recorded-id", request.id());
        var toolFailure =
                assertThrows(
                        IllegalStateException.class,
                        () -> replay.tool(() -> FIND).execute(request, null));
        assertNull(toolFailure.getMessage());
        assertEquals(
                "{\"items\":[true,null,1.5]}",
                replay.tool(FIND::retry).executeWithContext(request, null).resultText());
        replay.verifyComplete();
        assertEquals(
                List.of(
                        MODEL_REQUEST,
                        MODEL_ERROR,
                        MODEL_REQUEST,
                        MODEL_RESPONSE,
                        TOOL_CALL,
                        TOOL_ERROR,
                        TOOL_CALL,
                        TOOL_RESULT),
                replay.events().stream().map(ExecutionEvent::kind).toList());
        assertTrue(replay.warnings().isEmpty());
        assertTrue(replay.events().stream().allMatch(event -> event.provenance() == RECORDED));
    }

    @Test
    void toolFailureStageRequiresExplicitApproval() {
        var keys = new HashSet<>(KEYS);
        keys.remove("failureStage");
        record(
                true,
                new CapturePolicy(
                        EnumSet.allOf(CapturePolicy.Category.class),
                        keys,
                        Map.of(),
                        Set.of(),
                        Map.of()));
        var failure =
                assertThrows(
                        RecordingException.class,
                        () -> new LangChain4jReplay(store(), "one", "offline"));
        assertEquals(RecordingException.Code.RECORDING_PAYLOAD_UNAVAILABLE, failure.code());
        assertEquals(6, failure.eventNumber());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"failureType\":\"ToolReportedError\"}",
                "{\"failureType\":\"IllegalStateException\"}",
                "{\"failureType\":\"IllegalStateException\",\"failureStage\":\"private\"}"
            })
    void rejectsAmbiguousOrUnknownToolFailuresDuringPreflight(String json) {
        record(true, FULL);
        var events = new ArrayList<>(store().load("one").events());
        var error = events.get(5);
        assertEquals(TOOL_ERROR, error.kind());
        events.set(
                5,
                new ExecutionEvent(
                        error.scenarioId(),
                        error.executionId(),
                        error.eventId(),
                        error.sequence(),
                        error.invocation(),
                        error.kind(),
                        error.provenance(),
                        error.target(),
                        error.timestamp(),
                        null,
                        null,
                        EventJson.parseValue(json)));
        store().record("legacy", "original", SUCCEEDED, events, INLINE);
        var failure =
                assertThrows(
                        IllegalStateException.class,
                        () -> new LangChain4jReplay(store(), "legacy", "offline"));
        assertEquals(
                "REPLAY_INCOMPATIBLE_PAYLOAD kind=TOOL_ERROR sequence=5", failure.getMessage());
        assertNull(failure.getCause());
    }

    @Test
    void missingFailureEvidenceBlocksConstructionDespiteSuccessfulRetries() {
        var enabled = EnumSet.allOf(CapturePolicy.Category.class);
        enabled.remove(CapturePolicy.Category.FAILURE);
        record(true, policy(enabled));
        var failure =
                assertThrows(
                        RecordingException.class,
                        () ->
                                new LangChain4jReplay(
                                        store(), "one", "offline", IGNORE, Normalization.NONE));
        assertEquals(RecordingException.Code.RECORDING_PAYLOAD_UNAVAILABLE, failure.code());
        assertEquals(2, failure.eventNumber());
    }

    @Test
    void readOnlyPolicyCanCompareWithoutEnablingNewPayloadCapture() {
        record(false, FULL);
        var store = new RecordingStore(root, "demo", policy(Set.of()));
        var replay = new LangChain4jReplay(store, "one", "offline", FAIL, Normalization.NONE);
        replay.model(() -> PLAN).chat(QUESTION);
        var runtime = call("regenerated", "{ \"stamp\":7.0, \"id\":1 }");
        assertEquals("{\"items\":[true,null,1.5]}", replay.tool(() -> FIND).execute(runtime, null));
        replay.verifyComplete();
        assertTrue(
                replay.events().stream()
                        .allMatch(e -> e.payload().availability() == Availability.OMITTED));
    }

    @Test
    void modelDriftWarnsAndSkippedToolFailsCompletion() {
        record(false, FULL);
        var replay = new LangChain4jReplay(store(), "one", "offline");
        var model =
                replay.model(
                        ModelProvider.OTHER,
                        ChatRequestParameters.builder().temperature(0.7).build(),
                        () -> PLAN);
        model.chat(QUESTION);
        assertEquals(MODEL_REQUEST_DRIFT, replay.warnings().getFirst().code());
        var failure = assertThrows(RequestMatcher.Failure.class, replay::verifyComplete);
        assertEquals(REPLAY_UNCONSUMED_INTERACTION, failure.code());
        assertThrows(IllegalStateException.class, () -> model.chat(QUESTION));
    }

    @Test
    void strictDriftAndUnknownOperationsNeverProduceSubstitutions() {
        record(false, FULL);
        var replay = new LangChain4jReplay(store(), "one", "offline", FAIL, Normalization.NONE);
        var failure =
                assertThrows(
                        RequestMatcher.Failure.class,
                        () -> replay.model(() -> PLAN).chat("private prompt"));
        assertEquals(MODEL_REQUEST_DRIFT, failure.code());
        assertFalse(failure.getMessage().contains("private prompt"));
        assertTrue(replay.events().isEmpty());
        assertEquals(2, replay.unconsumed().size());
        var extra = new LangChain4jReplay(store(), "one", "other");
        assertEquals(
                REPLAY_UNMATCHED_INTERACTION,
                assertThrows(
                                RequestMatcher.Failure.class,
                                () -> extra.model(() -> Operation.once("extra")).chat(QUESTION))
                        .code());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"id\":2,\"stamp\":7}", "{\"id\":1,\"stamp\":8}", "bad-json"})
    void ignoresNoToolMismatchEvenUnderIgnore(String arguments) {
        record(false, FULL);
        var replay = new LangChain4jReplay(store(), "one", "offline", IGNORE, Normalization.NONE);
        replay.model(() -> PLAN).chat(QUESTION);
        var failure =
                assertThrows(
                        RequestMatcher.Failure.class,
                        () ->
                                replay.tool(() -> FIND)
                                        .execute(call("recorded-id", arguments), null));
        assertEquals(
                arguments.startsWith("{") ? REPLAY_TOOL_MISMATCH : RECORDING_PAYLOAD_UNAVAILABLE,
                failure.code());
        assertEquals(1, replay.unconsumed().size());
        assertEquals(2, replay.events().size());
        assertThrows(IllegalStateException.class, replay::verifyComplete);
    }

    @Test
    void onlyConfiguredNormalisationCanIgnoreAnArgument() {
        record(false, FULL);
        var rules = new Normalization(Set.of(), Map.of("lookup", Set.of("/stamp")));
        var replay = new LangChain4jReplay(store(), "one", "offline", FAIL, rules);
        replay.model(() -> PLAN).chat(QUESTION);
        replay.tool(() -> FIND).execute(call("different", "{\"id\":1,\"stamp\":9}"), null);
        replay.verifyComplete();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "{\"message\":{\"role\":\"assistant\"}}",
                "{\"message\":{\"role\":\"assistant\",\"content\":\"private\"},\"finishReason\":\"private\"}"
            })
    void incompatibleLaterResponseStopsPreflightWithoutExposingData(String json) {
        var events = new ArrayList<ExecutionEvent>();
        for (int i = 0; i < 2; i++) {
            var id = new Invocation("m" + i, null, "plan", null, i, 0);
            var response =
                    i == 0 ? "{\"message\":{\"role\":\"assistant\",\"content\":\"first\"}}" : json;
            events.add(observation(events.size(), id, MODEL_REQUEST, new Scalar("hello")));
            events.add(
                    observation(events.size(), id, MODEL_RESPONSE, EventJson.parseValue(response)));
        }
        store().record("one", "original", SUCCEEDED, events, INLINE);
        var failure =
                assertThrows(
                        IllegalStateException.class,
                        () -> new LangChain4jReplay(store(), "one", "offline"));
        assertTrue(failure.getMessage().contains("REPLAY_INCOMPATIBLE_PAYLOAD"));
        assertTrue(failure.getMessage().contains("sequence=3"));
        assertFalse(failure.getMessage().contains("private"));
        assertNull(failure.getCause());
    }

    @Test
    void duplicateRecordedCallIdsFailBeforeReplay() {
        var id = new Invocation("m", null, "plan", null, null, 0);
        var call = "{\"name\":\"lookup\",\"callId\":\"private\",\"arguments\":{}}";
        var payload =
                EventJson.parseValue(
                        "{\"message\":{\"role\":\"assistant\",\"toolCalls\":["
                                + call
                                + ","
                                + call
                                + "]}}");
        var events =
                List.of(
                        observation(0, id, MODEL_REQUEST, new Scalar("query")),
                        observation(1, id, MODEL_RESPONSE, payload));
        store().record("one", "original", SUCCEEDED, events, INLINE);
        var failure =
                assertThrows(
                        IllegalStateException.class,
                        () -> new LangChain4jReplay(store(), "one", "offline"));
        assertEquals("REPLAY_TOOL_ID_UNRESOLVED sequence=1", failure.getMessage());
    }

    @Test
    void recordedFailuresCannotChooseArbitraryExceptionClasses() {
        var id = new Invocation("m", null, "plan", null, null, 0);
        var events =
                List.of(
                        observation(0, id, MODEL_REQUEST, new Scalar("query")),
                        observation(
                                1,
                                id,
                                MODEL_ERROR,
                                ChatPayloads.failure("PrivateProviderException")));
        store().record("one", "original", FAILED, events, INLINE);
        var failure =
                assertThrows(
                        IllegalStateException.class,
                        () -> new LangChain4jReplay(store(), "one", "offline"));
        assertEquals(
                "REPLAY_INCOMPATIBLE_PAYLOAD kind=MODEL_ERROR sequence=1", failure.getMessage());
    }

    @Test
    void emptySuccessfulContentsSurviveContextReplay() {
        var capture = new LangChain4jCapture("demo", "original", FULL);
        var model =
                new ChatModel() {
                    @Override
                    public ChatResponse doChat(ChatRequest request) {
                        return ChatResponse.builder().aiMessage(AiMessage.from(CALL)).build();
                    }
                };
        capture.model(model, STUBBED, () -> PLAN).chat(QUESTION);
        var tool =
                new ToolExecutor() {
                    @Override
                    public String execute(ToolExecutionRequest request, Object id) {
                        return fail("unexpected string execution");
                    }

                    @Override
                    public ToolExecutionResult executeWithContext(
                            ToolExecutionRequest request, InvocationContext context) {
                        return ToolExecutionResult.builder().resultTextSupplier(() -> null).build();
                    }
                };
        capture.tool(tool, STUBBED, () -> FIND).executeWithContext(CALL, null).resultContents();
        capture.save(root, "one", SUCCEEDED, INLINE);
        var replay = new LangChain4jReplay(store(), "one", "offline");
        replay.model(() -> PLAN).chat(QUESTION);
        var result = replay.tool(() -> FIND).executeWithContext(CALL, null);
        assertFalse(result.isError());
        assertTrue(result.resultContents().isEmpty());
        assertEquals(TOOL_RESULT, replay.events().getLast().kind());
        replay.verifyComplete();
    }

    @Test
    void oneRuntimeIdCannotBeReassignedToADifferentSibling() {
        var other = call("other", "{\"id\":2}");
        var capture = new LangChain4jCapture("demo", "original", FULL);
        var model =
                new ChatModel() {
                    @Override
                    public ChatResponse doChat(ChatRequest request) {
                        return ChatResponse.builder()
                                .aiMessage(AiMessage.from(CALL, other))
                                .build();
                    }
                };
        capture.model(model, STUBBED, () -> PLAN).chat(QUESTION);
        var a = Operation.keyed("find", "a");
        var b = Operation.keyed("find", "b");
        capture.tool((request, id) -> "first", STUBBED, () -> a).execute(CALL, null);
        capture.tool((request, id) -> "second", STUBBED, () -> b).execute(other, null);
        capture.save(root, "one", SUCCEEDED, INLINE);
        var replay = new LangChain4jReplay(store(), "one", "offline");
        replay.model(() -> PLAN).chat(QUESTION);
        assertEquals(
                "second", replay.tool(() -> b).execute(call("runtime", other.arguments()), null));
        var failure =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                replay.tool(() -> a)
                                        .execute(call("runtime", CALL.arguments()), null));
        assertEquals("REPLAY_TOOL_ID_UNRESOLVED", failure.getMessage());
        assertEquals(1, replay.unconsumed().size());
    }

    private static ExecutionEvent observation(
            int sequence, Invocation id, Kind kind, Payload payload) {
        return new ExecutionEvent(
                "demo",
                "original",
                "e" + sequence,
                sequence,
                id,
                kind,
                STUBBED,
                new Model("OTHER", null, "effective-v1"),
                Instant.EPOCH,
                null,
                null,
                payload);
    }
}
