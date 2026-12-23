package dev.spancase.langchain4j;

import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.event.ExecutionEvent.Outcome.*;
import static dev.spancase.core.event.ExecutionEvent.Provenance.*;
import static dev.spancase.core.event.Payload.Availability.*;
import static dev.spancase.core.recording.CapturePolicy.Category;
import static dev.spancase.core.recording.RecordingStore.Storage.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.*;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.*;
import dev.langchain4j.model.chat.request.*;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.tool.*;
import dev.spancase.core.event.*;
import dev.spancase.core.event.Payload.*;
import dev.spancase.core.recording.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class LangChain4jCaptureTest {
    private static final CapturePolicy FULL =
            new CapturePolicy(
                    EnumSet.allOf(Category.class),
                    Set.of(
                            "messages",
                            "message",
                            "role",
                            "content",
                            "name",
                            "arguments",
                            "callId",
                            "toolCalls",
                            "failureType",
                            "failureStage",
                            "id",
                            "modelName",
                            "temperature",
                            "tools",
                            "description",
                            "outputLimit",
                            "password",
                            "items"),
                    Map.of(),
                    Set.of(),
                    Map.of());
    private static final ToolExecutionRequest CALL = toolCall("opaque", "{\"id\":42}");
    private static final ChatRequest INPUT =
            ChatRequest.builder().messages(UserMessage.from("hello")).build();
    private final LangChain4jCapture capture = new LangChain4jCapture("demo", "run", FULL);
    @TempDir Path root;

    private static ToolExecutionRequest toolCall(String id, String arguments) {
        return ToolExecutionRequest.builder().id(id).name("lookup").arguments(arguments).build();
    }

    private static ChatModel model(Supplier<AiMessage> response) {
        return new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                return ChatResponse.builder().aiMessage(response.get()).build();
            }
        };
    }

    private ChatModel turns(ToolExecutionRequest... calls) {
        return capture.model(
                model(() -> AiMessage.from(calls)), STUBBED, () -> Operation.positional("turn"));
    }

    @Test
    void convenienceOverloadsReachTheExactDelegateOnceAndCaptureEachExchange() {
        var messages = new ChatMessage[] {UserMessage.from("array")};
        List<ChatMessage> list = List.of(UserMessage.from("list"));
        var arrayResponse =
                ChatResponse.builder().aiMessage(AiMessage.from("array response")).build();
        var listResponse =
                ChatResponse.builder().aiMessage(AiMessage.from("list response")).build();
        var count = new AtomicInteger();
        var delegate =
                new ChatModel() {
                    @Override
                    public String chat(String text) {
                        assertEquals("hi", text);
                        count.incrementAndGet();
                        return "custom";
                    }

                    @Override
                    public ChatResponse chat(ChatMessage... input) {
                        assertSame(messages, input);
                        count.incrementAndGet();
                        return arrayResponse;
                    }

                    @Override
                    public ChatResponse chat(List<ChatMessage> input) {
                        assertSame(list, input);
                        count.incrementAndGet();
                        return listResponse;
                    }
                };
        var decorated = capture.model(delegate, LIVE, () -> Operation.positional("turn"));
        assertEquals("custom", decorated.chat("hi"));
        assertSame(arrayResponse, decorated.chat(messages));
        assertSame(listResponse, decorated.chat(list));
        assertEquals(3, count.get());
        var saved = capture.save(root, "overloads", SUCCEEDED, INLINE);
        assertTrue(saved.requestFingerprints().isEmpty());
        assertEquals(PARTIAL, saved.events().getFirst().payload().availability());
        var comparison =
                new RecordingStore(root, "demo", FULL)
                        .matcher("overloads")
                        .match(saved.events().getFirst());
        assertEquals(
                RequestMatcher.Code.MODEL_REQUEST_DRIFT_UNAVAILABLE,
                comparison.warning().orElseThrow().code());
        var expected = List.of("hi", "custom", "array", "array response", "list", "list response");
        assertEquals(expected.size(), saved.events().size());
        for (int i = 0; i < expected.size(); i++) {
            var event = saved.events().get(i);
            assertEquals(i % 2 == 0 ? MODEL_REQUEST : MODEL_RESPONSE, event.kind());
            assertTrue(
                    EventJson.writePayload(event.payload())
                            .contains("\"" + expected.get(i) + "\""));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedMergePreservesTheAttemptBeforeANewTurnOrExplicitRetry(boolean retry) {
        var failure = new IllegalArgumentException("private merge details");
        var merges = new AtomicInteger();
        var defaults =
                new DefaultChatRequestParameters(DefaultChatRequestParameters.builder()) {
                    @Override
                    public ChatRequestParameters overrideWith(ChatRequestParameters parameters) {
                        if (merges.getAndIncrement() == 0) throw failure;
                        return ChatRequestParameters.builder().modelName("internal-model").build();
                    }
                };
        var reads = new AtomicInteger();
        var calls = new AtomicInteger();
        var delegate =
                new ChatModel() {
                    @Override
                    public ChatRequestParameters defaultRequestParameters() {
                        reads.incrementAndGet();
                        return defaults;
                    }

                    @Override
                    public ChatResponse doChat(ChatRequest actual) {
                        calls.incrementAndGet();
                        assertEquals("internal-model", actual.modelName());
                        return ChatResponse.builder().aiMessage(AiMessage.from("ok")).build();
                    }
                };
        var turn = Operation.positional("turn");
        var operations = new ArrayDeque<>(List.of(turn, retry ? turn.retry() : turn));
        var model = capture.model(delegate, STUBBED, operations::remove);
        assertSame(failure, assertThrows(IllegalArgumentException.class, () -> model.chat(INPUT)));
        assertEquals(2, capture.events().size());
        assertEquals("ok", model.chat("hello"));
        var saved = capture.save(root, "merge", SUCCEEDED, INLINE);
        var events = saved.events();
        assertEquals(
                List.of(MODEL_REQUEST, MODEL_ERROR, MODEL_REQUEST, MODEL_RESPONSE),
                events.stream().map(ExecutionEvent::kind).toList());
        assertEquals(REDACTED, events.getFirst().payload().availability());
        assertEquals(ChatPayloads.failure("IllegalArgumentException"), events.get(1).payload());
        assertEquals(Set.of(2L), saved.requestFingerprints().keySet());
        var first = events.getFirst().invocation();
        var second = events.get(2).invocation();
        assertEquals(retry, first.id().equals(second.id()));
        assertEquals(retry ? 1 : 0, second.attempt());
        assertEquals(retry ? 0 : 1, second.position());
        assertEquals(2, reads.get());
        assertEquals(2, merges.get());
        assertEquals(1, calls.get());
        assertTrue(operations.isEmpty());
    }

    @ParameterizedTest
    @CsvSource({
        "false, true, internal-B, false",
        "true, false, internal-B, false",
        "true, true, internal-B, false",
        "true, true, internal-A, true",
        "false, true, internal-A, true"
    })
    void retryChecksTheEstablishedModelBeforeDelegationAndMasking(
            boolean mask, boolean setupFailure, String lastName, boolean allowed) throws Exception {
        var policy =
                mask
                        ? new CapturePolicy(
                                FULL.enabled(),
                                Set.of(
                                        "modelName",
                                        "messages",
                                        "role",
                                        "content",
                                        "failureType",
                                        "message"),
                                Map.of(),
                                Set.of(),
                                Map.of("hide", "internal-"))
                        : FULL;
        var run = new LangChain4jCapture("demo", "run", policy);
        var turn = Operation.once("turn");
        var delegates = new AtomicInteger();
        var first =
                run.model(
                        model(
                                () -> {
                                    delegates.incrementAndGet();
                                    throw new IllegalArgumentException("first attempt");
                                }),
                        STUBBED,
                        () -> turn);
        assertThrows(
                IllegalArgumentException.class,
                () -> first.chat(INPUT.toBuilder().modelName("internal-A").build()));
        if (setupFailure) {
            var setup =
                    run.model(
                            new ChatModel() {
                                @Override
                                public ChatRequestParameters defaultRequestParameters() {
                                    throw new IllegalArgumentException("setup");
                                }
                            },
                            STUBBED,
                            turn::retry);
            assertThrows(IllegalArgumentException.class, () -> setup.chat(INPUT));
        }
        var last =
                run.model(
                        model(
                                () -> {
                                    delegates.incrementAndGet();
                                    return AiMessage.from("ok");
                                }),
                        STUBBED,
                        turn::retry);
        var request = INPUT.toBuilder().modelName(lastName).build();
        if (allowed) {
            assertEquals("ok", last.chat(request).aiMessage().text());
            assertEquals(2, delegates.get());
            var saved = run.save(root, "retry", SUCCEEDED, INLINE);
            assertEquals(2, saved.events().getLast().invocation().attempt());
            if (mask) {
                assertTrue(saved.requestFingerprints().isEmpty());
                assertFalse(
                        Files.readString(root.resolve("demo/recordings/retry/events.jsonl"))
                                .contains("internal-"));
            }
        } else {
            var error = assertThrows(IllegalStateException.class, () -> last.chat(request));
            assertFalse(error.getMessage().contains("internal-"));
            assertEquals(1, delegates.get());
            assertThrows(
                    IllegalStateException.class, () -> run.save(root, "invalid", FAILED, INLINE));
        }
        if (mask)
            for (var event : run.events())
                assertFalse(EventJson.write(event).contains("internal-"));
    }

    @Test
    void unrecordableSetupFailurePreservesOriginalExceptionAndPreventsPublication() {
        var failure = new IllegalStateException("private details");
        var delegate =
                new ChatModel() {
                    @Override
                    public ChatRequestParameters defaultRequestParameters() {
                        throw failure;
                    }
                };
        var model = capture.model(delegate, STUBBED, () -> Operation.once("unsafe operation"));
        assertSame(failure, assertThrows(IllegalStateException.class, () -> model.chat(INPUT)));
        assertThrows(
                IllegalStateException.class, () -> capture.save(root, "invalid", FAILED, INLINE));
    }

    @Test
    void failureInInheritedRequestConstructionCannotDisappearFromTheRecording() {
        var model =
                capture.model(
                        model(() -> fail("unexpected delegation")),
                        STUBBED,
                        () -> Operation.once("turn"));
        assertThrows(IllegalArgumentException.class, () -> model.chat(List.<ChatMessage>of()));
        var saved = capture.save(root, "construction", FAILED, INLINE);
        assertEquals(
                List.of(MODEL_REQUEST, MODEL_ERROR),
                saved.events().stream().map(ExecutionEvent::kind).toList());
        assertTrue(saved.requestFingerprints().isEmpty());
    }

    @Test
    void matchingSeesEffectiveToolAndSamplingDefaultsWithoutApplyingThemTwice() {
        var baseline = sample(0.4, "lookup", INPUT);
        baseline.save(root, "defaults", SUCCEEDED, INLINE);
        var store = new RecordingStore(root, "demo", FULL);
        var recorded = store.load("defaults");
        assertEquals(Set.of(0L), recorded.requestFingerprints().keySet());
        for (var changed : List.of(sample(0.9, "lookup", INPUT), sample(0.4, "search", INPUT))) {
            var match = store.matcher("defaults").match(changed.events().getFirst());
            assertEquals(
                    RequestMatcher.Code.MODEL_REQUEST_DRIFT, match.warning().orElseThrow().code());
        }
        var explicit = sample(0.9, "lookup", INPUT.toBuilder().temperature(0.4).build());
        assertEquals(
                RequestMatcher.Comparison.EQUAL,
                store.matcher("defaults").match(explicit.events().getFirst()).comparison());
    }

    private static LangChain4jCapture sample(
            double temperature, String tool, ChatRequest explicit) {
        var run = new LangChain4jCapture("demo", "run", FULL);
        var defaultsRead = new AtomicInteger();
        var delegate =
                new ChatModel() {
                    @Override
                    public ChatRequestParameters defaultRequestParameters() {
                        defaultsRead.incrementAndGet();
                        return ChatRequestParameters.builder()
                                .temperature(temperature)
                                .toolSpecifications(ToolSpecification.builder().name(tool).build())
                                .build();
                    }

                    @Override
                    public ChatResponse doChat(ChatRequest actual) {
                        assertEquals(
                                explicit.temperature() == null
                                        ? temperature
                                        : explicit.temperature(),
                                actual.temperature());
                        assertEquals(tool, actual.toolSpecifications().getFirst().name());
                        return ChatResponse.builder().aiMessage(AiMessage.from("answer")).build();
                    }
                };
        run.model(delegate, STUBBED, () -> Operation.once("plan")).chat(explicit);
        assertEquals(1, defaultsRead.get());
        return run;
    }

    @Test
    void retryComparesNamesEvenWhenNeitherCanBeAnEventLabel() {
        var turn = Operation.once("turn");
        var first =
                capture.model(
                        model(
                                () -> {
                                    throw new IllegalStateException("delegate failure");
                                }),
                        STUBBED,
                        () -> turn);
        var retry = capture.model(model(() -> fail("unexpected delegation")), STUBBED, turn::retry);
        assertThrows(
                IllegalStateException.class,
                () -> first.chat(INPUT.toBuilder().modelName("").build()));
        assertThrows(
                IllegalStateException.class,
                () -> retry.chat(INPUT.toBuilder().modelName("model\n").build()));
        assertEquals(2, capture.events().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"org/my-model", "", "model\n"})
    void delegateDecidesWhetherNonLabelModelNamesAreValid(String name) {
        var delegate =
                new ChatModel() {
                    @Override
                    public ChatResponse doChat(ChatRequest request) {
                        assertEquals(name, request.modelName());
                        return ChatResponse.builder().aiMessage(AiMessage.from("ok")).build();
                    }
                };
        for (var policy : List.of(CapturePolicy.metadataOnly(), FULL)) {
            var run = new LangChain4jCapture("demo", "run", policy);
            var model = run.model(delegate, STUBBED, () -> Operation.once("turn"));
            assertEquals(
                    "ok", model.chat(INPUT.toBuilder().modelName(name).build()).aiMessage().text());
            var recording = run.save(root, policy == FULL ? "full" : "metadata", SUCCEEDED, INLINE);
            assertEquals(2, recording.events().size());
            for (var event : recording.events())
                assertNull(((ExecutionEvent.Model) event.target()).name());
        }
    }

    @Test
    void capturesDefaultModelMetadataAndKeepsNonLabelNamesOutOfMetadata() {
        var defaults = ChatRequestParameters.builder().modelName("small").build();
        var delegate =
                new ChatModel() {
                    @Override
                    public ChatRequestParameters defaultRequestParameters() {
                        return defaults;
                    }

                    @Override
                    public ChatResponse doChat(ChatRequest request) {
                        return ChatResponse.builder().aiMessage(AiMessage.from("ok")).build();
                    }
                };
        var model = capture.model(delegate, LIVE, () -> Operation.positional("turn"));
        assertSame(defaults, model.defaultRequestParameters());
        model.chat(INPUT.toBuilder().temperature(0.25).maxOutputTokens(80).build());
        model.chat(INPUT.toBuilder().modelName("org/model").build());
        var events = capture.save(root, "defaults", SUCCEEDED, INLINE).events();
        assertEquals(
                new ExecutionEvent.Model("OTHER", "small", "effective-v1"),
                events.getFirst().target());
        assertEquals(
                new ExecutionEvent.Model("OTHER", null, "effective-v1"), events.get(2).target());
        var request = (ObjectValue) events.getFirst().payload();
        assertEquals(CAPTURED, request.availability());
        assertEquals(new Scalar("small"), request.fields().get("modelName"));
        assertEquals(new Scalar(80), request.fields().get("outputLimit"));
        assertEquals(
                new Scalar(new java.math.BigDecimal("0.25")), request.fields().get("temperature"));
    }

    @Test
    void metadataOnlyPreservesTheRequestOptionsAndResponseWithoutReadingLazyResults() {
        var metadata = new LangChain4jCapture("demo", "run");
        var request = INPUT.toBuilder().modelName("small").temperature(0.5).build();
        var options =
                ChatRequestOptions.builder().addListenerAttribute("private", "discard").build();
        var response = ChatResponse.builder().aiMessage(AiMessage.from(CALL)).build();
        var delegate =
                new ChatModel() {
                    @Override
                    public ChatResponse chat(ChatRequest actual, ChatRequestOptions actualOptions) {
                        assertSame(request, actual);
                        assertSame(options, actualOptions);
                        return response;
                    }

                    @Override
                    public ModelProvider provider() {
                        return ModelProvider.OLLAMA;
                    }

                    @Override
                    public Set<Capability> supportedCapabilities() {
                        return Set.of(Capability.RESPONSE_FORMAT_JSON_SCHEMA);
                    }
                };
        var model = metadata.model(delegate, LIVE, () -> Operation.once("plan"));
        assertEquals(delegate.provider(), model.provider());
        assertEquals(delegate.supportedCapabilities(), model.supportedCapabilities());
        assertSame(response, model.chat(request, options));
        var lazy =
                ToolExecutionResult.builder()
                        .resultTextSupplier(() -> fail("unexpected inspection"))
                        .build();
        var context = InvocationContext.builder().chatMemoryId("private").build();
        var tool = metadata.tool(contextTool(context, lazy), STUBBED, () -> Operation.once("find"));
        assertSame(lazy, tool.executeWithContext(CALL, context));
        var events = metadata.save(root, "metadata", SUCCEEDED, INLINE).events();
        assertEquals(new ExecutionEvent.Model("OLLAMA", "small"), events.getFirst().target());
        assertEquals(
                List.of(LIVE, LIVE, STUBBED, STUBBED),
                events.stream().map(ExecutionEvent::provenance).toList());
        assertTrue(events.stream().allMatch(e -> e.payload().availability() == OMITTED));
        assertThrows(IllegalStateException.class, () -> model.chat(request, options));
    }

    private static ToolExecutor contextTool(
            InvocationContext expected, ToolExecutionResult result) {
        return new ToolExecutor() {
            @Override
            public String execute(ToolExecutionRequest request, Object id) {
                return fail("lost context");
            }

            @Override
            public ToolExecutionResult executeWithContext(
                    ToolExecutionRequest request, InvocationContext actual) {
                assertSame(CALL, request);
                assertSame(expected, actual);
                return result;
            }
        };
    }

    @Test
    void fullCaptureWaitsForTheFirstReadAndPreservesLazyResultMetadata() {
        turns(CALL).chat(INPUT);
        var attempts = new AtomicInteger();
        var value = new Object();
        var original =
                ToolExecutionResult.builder()
                        .result(value)
                        .attributes(Map.of("source", "test"))
                        .resultTextSupplier(() -> "answer-" + attempts.incrementAndGet())
                        .build();
        var tool = capture.tool(contextTool(null, original), LIVE, () -> Operation.once("find"));
        var observed = tool.executeWithContext(CALL, null);
        assertSame(value, observed.result());
        assertEquals(original.attributes(), observed.attributes());
        assertEquals(TOOL_CALL, capture.events().getLast().kind());
        assertThrows(
                IllegalStateException.class, () -> capture.save(root, "unread", SUCCEEDED, INLINE));
        assertEquals(0, attempts.get());
        assertEquals("answer-1", observed.resultText());
        assertEquals("answer-1", observed.resultText());
        var events = capture.save(root, "read", SUCCEEDED, INLINE).events();
        assertEquals(1, attempts.get());
        assertEquals(4, events.size());
        assertEquals(new Scalar("answer-1"), events.getLast().payload());
    }

    @Test
    void catchingAReentrantCallCannotRestorePublication() {
        var sibling = toolCall("second", "{}");
        turns(CALL, sibling).chat(INPUT);
        var nested =
                capture.tool(
                        (request, id) -> fail("nested delegate ran"),
                        LIVE,
                        () -> Operation.once("nested"));
        var outer =
                capture.tool(
                        (request, id) -> {
                            assertThrows(
                                    IllegalStateException.class, () -> nested.execute(sibling, id));
                            return "handled";
                        },
                        LIVE,
                        () -> Operation.once("outer"));
        assertEquals("handled", outer.execute(CALL, null));
        assertThrows(
                IllegalStateException.class,
                () -> capture.save(root, "invalid", SUCCEEDED, INLINE));
    }

    @Test
    void nullLazyTextIsAnEmptyContentsListAndCompletesOnlyOnce() {
        turns(CALL).chat(INPUT);
        var reads = new AtomicInteger();
        var original =
                ToolExecutionResult.builder()
                        .resultTextSupplier(
                                () -> {
                                    reads.incrementAndGet();
                                    return null;
                                })
                        .build();
        var observed =
                capture.tool(contextTool(null, original), LIVE, () -> Operation.once("find"))
                        .executeWithContext(CALL, null);
        assertTrue(observed.resultContents().isEmpty());
        assertTrue(observed.resultContents().isEmpty());
        assertThrows(IllegalStateException.class, observed::resultText);
        assertEquals(1, reads.get());
        var events = capture.save(root, "empty", SUCCEEDED, INLINE).events();
        assertEquals(4, events.size());
        assertEquals(TOOL_RESULT, events.getLast().kind());
        assertEquals(new Scalar(null), events.getLast().payload());
    }

    @Test
    void eagerContextResultIsRecordedImmediatelyAndRetainsItsIdentity() {
        turns(CALL).chat(INPUT);
        var original = ToolExecutionResult.builder().resultText("eager").build();
        var tool = capture.tool(contextTool(null, original), LIVE, () -> Operation.once("find"));
        assertSame(original, tool.executeWithContext(CALL, null));
        assertEquals(new Scalar("eager"), capture.events().getLast().payload());
    }

    @Test
    void toolReportedFailuresRemainFailuresAndReturnTheSameObject() {
        turns(CALL).chat(INPUT);
        var error =
                ToolExecutionResult.builder().isError(true).resultText("private details").build();
        var tool = capture.tool(contextTool(null, error), LIVE, () -> Operation.once("find"));
        assertSame(error, tool.executeWithContext(CALL, null));
        var last = capture.save(root, "error", FAILED, EXTERNAL).events().getLast();
        assertEquals(TOOL_ERROR, last.kind());
        assertEquals(PARTIAL, last.payload().availability());
        assertEquals(
                new Scalar("ToolReportedError"),
                ((ObjectValue) last.payload()).fields().get("failureType"));
        assertFalse(EventJson.write(last).contains("private details"));
    }

    @Test
    void thrownFailuresPreserveTheExceptionAndOnlyExplicitRetriesReuseAnInvocation() {
        var failure = new IllegalArgumentException("raw private details");
        var step = new AtomicInteger();
        var operations =
                new ArrayDeque<>(
                        List.of(
                                Operation.positional("turn"),
                                Operation.positional("turn").retry(),
                                Operation.positional("turn")));
        var model =
                capture.model(
                        model(
                                () ->
                                        switch (step.getAndIncrement()) {
                                            case 0 -> throw failure;
                                            case 1 -> AiMessage.from(CALL);
                                            default -> AiMessage.from("done");
                                        }),
                        LIVE,
                        operations::remove);
        assertSame(failure, assertThrows(IllegalArgumentException.class, () -> model.chat(INPUT)));
        model.chat(INPUT);
        var memoryId = new Object();
        var lookup = Operation.keyed("find", "primary");
        var tool =
                capture.tool(
                        (request, actual) -> {
                            assertSame(memoryId, actual);
                            throw failure;
                        },
                        LIVE,
                        () -> lookup);
        assertSame(
                failure,
                assertThrows(IllegalArgumentException.class, () -> tool.execute(CALL, memoryId)));
        var retry = capture.tool((request, id) -> "OK", RECORDED, lookup::retry);
        assertEquals("OK", retry.execute(CALL, memoryId));
        assertEquals("done", model.chat("next"));
        var events = capture.save(root, "attempts", SUCCEEDED, INLINE).events();
        assertEquals(
                List.of(
                        MODEL_REQUEST,
                        MODEL_ERROR,
                        MODEL_REQUEST,
                        MODEL_RESPONSE,
                        TOOL_CALL,
                        TOOL_ERROR,
                        TOOL_CALL,
                        TOOL_RESULT,
                        MODEL_REQUEST,
                        MODEL_RESPONSE),
                events.stream().map(ExecutionEvent::kind).toList());
        for (int first : List.of(0, 4)) {
            assertEquals(
                    events.get(first).invocation().id(), events.get(first + 2).invocation().id());
            assertEquals(1, events.get(first + 2).invocation().attempt());
            assertEquals(
                    first == 0
                            ? ChatPayloads.failure("IllegalArgumentException")
                            : ChatPayloads.toolFailure(
                                    "IllegalArgumentException",
                                    ChatPayloads.ToolFailureStage.EXECUTION),
                    events.get(first + 1).payload());
        }
        assertEquals("primary", events.get(6).invocation().occurrenceKey());
        assertEquals(RECORDED, events.get(6).provenance());
        assertEquals(RECORDED, events.get(7).provenance());
        assertEquals(1, events.get(8).invocation().position());
        assertNotEquals(events.getFirst().invocation().id(), events.getLast().invocation().id());
    }

    @Test
    void providerIdsAreScopedToEachParentAndCallsCanExecuteOutOfOrder() {
        var second = toolCall("second", "{\"id\":43}");
        var model = turns(CALL, second);
        var tool = capture.tool((request, id) -> "OK", STUBBED, () -> Operation.positional("find"));
        for (int i = 0; i < 2; i++) {
            model.chat(INPUT);
            tool.execute(second, null);
            tool.execute(CALL, null);
        }
        var events = capture.save(root, "multiple", SUCCEEDED, INLINE).events();
        for (int i : List.of(0, 6)) {
            var parent = events.get(i).invocation().id();
            assertEquals(parent, events.get(i + 2).invocation().parentId());
            assertEquals(parent, events.get(i + 4).invocation().parentId());
            assertEquals(0, events.get(i + 2).invocation().position());
            assertEquals(1, events.get(i + 4).invocation().position());
        }
    }

    @Test
    void currentRequestWithReusedProviderIdCanRunWithNewArguments() {
        var next = toolCall(CALL.id(), "{\"id\":43}");
        turns(CALL).chat(INPUT);
        turns(next).chat(INPUT);
        var tool = capture.tool((request, id) -> "OK", LIVE, () -> Operation.once("find"));
        assertEquals("OK", tool.execute(next.toBuilder().build(), null));
        var events = capture.save(root, "current", SUCCEEDED, INLINE).events();
        assertEquals(events.get(3).invocation().id(), events.get(4).invocation().parentId());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "opaque")
    void rejectsStaleArgumentsEvenWhenTheIdAndNameMatch(String id) {
        var stale = toolCall(id, "{\"id\":\"private\"}");
        var current = toolCall(id, "{\"id\":43}");
        var queue = new ArrayDeque<>(List.of(stale, current));
        var run = new LangChain4jCapture("demo", "run");
        var model =
                run.model(
                        model(() -> AiMessage.from(queue.remove())),
                        STUBBED,
                        () -> Operation.positional("turn"));
        model.chat(INPUT);
        model.chat(INPUT);
        var tool =
                run.tool(
                        (request, memory) -> fail("stale tool executed"),
                        LIVE,
                        () -> Operation.once("find"));
        var error = assertThrows(IllegalStateException.class, () -> tool.execute(stale, null));
        assertFalse(error.getMessage().contains("private"));
        assertEquals(4, run.events().size());
        assertThrows(IllegalStateException.class, () -> run.save(root, "stale", FAILED, INLINE));
    }

    @Test
    void unknownDuplicateAndAlreadyConsumedCallsNeverRun() {
        for (String problem : List.of("missing", "ambiguous", "unknown", "reused")) {
            var run = new LangChain4jCapture("test", "run");
            if (!problem.equals("missing")) {
                var ai =
                        problem.equals("ambiguous")
                                ? AiMessage.from(CALL, CALL)
                                : AiMessage.from(CALL);
                run.model(model(() -> ai), STUBBED, () -> Operation.once("turn")).chat(INPUT);
            }
            var count = new AtomicInteger();
            var tool =
                    run.tool(
                            (request, id) -> "ok" + count.incrementAndGet(),
                            LIVE,
                            () -> Operation.positional("find"));
            if (problem.equals("reused")) tool.execute(CALL, null);
            var call = problem.equals("unknown") ? toolCall("other", "{}") : CALL;
            assertThrows(IllegalStateException.class, () -> tool.execute(call, null));
            assertEquals(problem.equals("reused") ? 1 : 0, count.get());
            assertThrows(IllegalStateException.class, () -> run.save(root, "bad", FAILED, INLINE));
        }
    }

    @Test
    void duplicateLogicalKeysAreRejectedBeforeDelegation() {
        var id = Operation.keyed("turn", "primary");
        var model = capture.model(model(() -> AiMessage.from("ok")), LIVE, () -> id);
        model.chat(INPUT);
        assertThrows(IllegalStateException.class, () -> model.chat(INPUT));
        assertEquals(2, capture.events().size());
    }

    @Test
    void malformedOrSensitiveJsonNeverFallsBackToRawStrings() {
        var call = toolCall("id", "{\"password\":\"private\",\"id\":1,\"secret@example.org\":0}");
        var bad = toolCall("bad", "{\"id\":1,\"id\":\"private\"}");
        turns(call, bad).chat(INPUT);
        var executor =
                capture.tool(
                        (request, id) -> "{\"items\":[null,0.12],\"password\":\"private\"}",
                        LIVE,
                        () -> Operation.positional("find"));
        executor.execute(call, null);
        executor.execute(bad, null);
        for (var event : capture.events()) {
            String json = EventJson.write(event);
            assertFalse(json.contains("private"));
            assertFalse(json.contains("secret@example.org"));
            assertFalse(json.contains("password"));
        }
        var events = capture.save(root, "filtered", SUCCEEDED, EXTERNAL).events();
        assertEquals(PARTIAL, events.get(1).payload().availability());
        assertEquals(PARTIAL, events.get(2).payload().availability());
        assertEquals(PARTIAL, events.get(3).payload().availability());
        assertEquals(REDACTED, events.get(4).payload().availability());
        assertEquals(new Scalar(1), ((ObjectValue) events.get(2).payload()).fields().get("id"));
    }
}
