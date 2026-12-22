package dev.spancase.langchain4j;

import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.event.ExecutionEvent.Outcome.*;
import static dev.spancase.core.event.ExecutionEvent.Provenance.*;
import static dev.spancase.core.event.Payload.Availability.*;
import static dev.spancase.core.recording.CapturePolicy.Category;
import static dev.spancase.core.recording.RecordingStore.Storage.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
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
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
                            "id",
                            "modelName",
                            "temperature",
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
        assertEquals(new ExecutionEvent.Model("OTHER", "small"), events.getFirst().target());
        assertEquals(new ExecutionEvent.Model("OTHER", null), events.get(2).target());
        var request = (ObjectValue) events.getFirst().payload();
        assertEquals(CAPTURED, request.availability());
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
    void toolReportedFailuresRemainFailuresAndReturnTheSameObject() {
        turns(CALL).chat(INPUT);
        var error =
                ToolExecutionResult.builder().isError(true).resultText("private details").build();
        var tool = capture.tool(contextTool(null, error), LIVE, () -> Operation.once("find"));
        assertSame(error, tool.executeWithContext(CALL, null));
        var last = capture.save(root, "error", FAILED, EXTERNAL).events().getLast();
        assertEquals(TOOL_ERROR, last.kind());
        assertEquals(ChatPayloads.failure("ToolReportedError"), last.payload());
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
                    ChatPayloads.failure("IllegalArgumentException"),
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
