package dev.spancase.langchain4j;

import static dev.spancase.core.contract.Contracts.*;
import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.event.ExecutionEvent.Outcome.SUCCEEDED;
import static dev.spancase.core.event.ExecutionEvent.Provenance.STUBBED;
import static dev.spancase.core.recording.CapturePolicy.Category;
import static dev.spancase.core.recording.RecordingStore.Storage.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.langchain4j.agent.tool.*;
import dev.langchain4j.data.message.*;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.*;
import dev.spancase.core.contract.ContractResult;
import dev.spancase.core.event.*;
import dev.spancase.core.event.Payload.*;
import dev.spancase.core.recording.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class ReferenceAgentTest {
    private static final List<ExecutionEvent.Kind> LOOKUP_EVENTS =
            List.of(
                    MODEL_REQUEST,
                    MODEL_RESPONSE,
                    TOOL_CALL,
                    TOOL_RESULT,
                    MODEL_REQUEST,
                    MODEL_RESPONSE);

    private interface Assistant {
        String answer(String prompt);
    }

    private static final Set<String> KEYS =
            Set.of(
                    "messages",
                    "message",
                    "role",
                    "content",
                    "toolCalls",
                    "name",
                    "callId",
                    "arguments",
                    "customerId",
                    "tools",
                    "description",
                    "parameters",
                    "type",
                    "properties",
                    "required",
                    "additionalProperties",
                    "toolChoice",
                    "modelName",
                    "failureType",
                    "failureStage",
                    "finishReason");

    private static final CapturePolicy FULL =
            policy(
                    Set.of(
                            Category.MODEL_REQUEST,
                            Category.MODEL_RESPONSE,
                            Category.TOOL_ARGUMENTS,
                            Category.TOOL_RESULT));

    private static CapturePolicy policy(Set<Category> enabled) {
        return new CapturePolicy(enabled, KEYS, Map.of(), Set.of(), Map.of());
    }

    private static final class ScriptedModel implements ChatModel {
        private int calls;

        @Override
        public ChatResponse doChat(ChatRequest request) {
            calls++;
            if (request.messages().getLast() instanceof ToolExecutionResultMessage result) {
                assertEquals("provider-call-7", result.id());
                var answer = Boolean.TRUE.equals(result.isError()) ? "Recovered" : result.text();
                return ChatResponse.builder().aiMessage(AiMessage.from(answer)).build();
            }
            assertEquals("lookup_customer", request.toolSpecifications().getFirst().name());
            var call =
                    ToolExecutionRequest.builder()
                            .id("provider-call-7")
                            .name("lookup_customer")
                            .arguments("{\"customerId\":\"42\"}")
                            .build();
            return ChatResponse.builder().aiMessage(AiMessage.from(call)).build();
        }
    }

    private static Assistant assistant(ChatModel model, ToolExecutor tool) {
        return assistantBuilder(model, tool).build();
    }

    private static AiServices<Assistant> assistantBuilder(ChatModel model, ToolExecutor tool) {
        var spec =
                ToolSpecification.builder()
                        .name("lookup_customer")
                        .description("Look up a customer by ID")
                        .parameters(
                                JsonObjectSchema.builder()
                                        .addStringProperty("customerId")
                                        .required("customerId")
                                        .build())
                        .build();
        return AiServices.builder(Assistant.class)
                .chatModel(model)
                .toolProvider(request -> ToolProviderResult.builder().add(spec, tool).build());
    }

    private static String findCustomer(ChatModel model, ToolExecutor tool) {
        // Surface the original matcher failure instead of feeding it back to the model.
        return assistantBuilder(model, tool)
                .toolExecutionErrorHandler(ToolExecutionErrorHandler.failInvocation())
                .build()
                .answer("Find a customer");
    }

    private static LangChain4jCapture run(CapturePolicy policy) {
        var capture = new LangChain4jCapture("lookup", "run-1", policy);
        var script = new ScriptedModel();
        var lookups = new AtomicInteger();
        var model = capture.model(script, STUBBED, () -> Operation.positional("model-turn"));
        var tool =
                capture.tool(
                        (request, memoryId) -> {
                            lookups.incrementAndGet();
                            assertEquals("{\"customerId\":\"42\"}", request.arguments());
                            return "Customer 42";
                        },
                        STUBBED,
                        () -> Operation.once("lookup"));
        assertEquals("Customer 42", findCustomer(model, tool));
        assertEquals(2, script.calls);
        assertEquals(1, lookups.get());
        return capture;
    }

    @Test
    void demonstratesOfflineReplayAndToolMismatch(@TempDir Path root) {
        var saved = run(FULL).save(root, "example", SUCCEEDED, INLINE);
        assertEquals(LOOKUP_EVENTS, saved.events().stream().map(ExecutionEvent::kind).toList());
        System.out.println("RECORD      PASS  Two model turns and one customer lookup recorded");

        var store = new RecordingStore(root, "lookup", FULL);
        replayLookup(offline(store, "replay"));
        System.out.println("REPLAY      PASS  All six events verified offline");

        rejectWrongCustomer(offline(store, "regression"));
        System.out.println("REGRESSION  PASS  Wrong customer ID rejected (REPLAY_TOOL_MISMATCH)");
    }

    private static LangChain4jReplay offline(RecordingStore store, String executionId) {
        return new LangChain4jReplay(
                store, "example", executionId, RequestMatcher.DriftPolicy.FAIL, Normalization.NONE);
    }

    private static void replayLookup(LangChain4jReplay replay) {
        var model = replay.model(() -> Operation.positional("model-turn"));
        var tool = replay.tool(() -> Operation.once("lookup"));
        assertEquals("Customer 42", findCustomer(model, tool));
        replay.verifyComplete();
        assertTrue(replay.warnings().isEmpty());
        assertEquals(LOOKUP_EVENTS, replay.events().stream().map(ExecutionEvent::kind).toList());
        for (var event : replay.events())
            assertEquals(ExecutionEvent.Provenance.RECORDED, event.provenance());
    }

    private static void rejectWrongCustomer(LangChain4jReplay replay) {
        var model = replay.model(() -> Operation.positional("model-turn"));
        var tool = replay.tool(() -> Operation.once("lookup"));
        var buggyLookup =
                contextTool(
                        (request, context) -> {
                            assertEquals("{\"customerId\":\"42\"}", request.arguments());
                            // The application changes just the ID after the recorded model has made
                            // its decision.
                            var forwarded =
                                    request.toBuilder()
                                            .arguments("{\"customerId\":\"43\"}")
                                            .build();
                            return tool.executeWithContext(forwarded, context);
                        });
        var failure =
                assertThrowsExactly(
                        RequestMatcher.Failure.class, () -> findCustomer(model, buggyLookup));
        assertEquals(RequestMatcher.Code.REPLAY_TOOL_MISMATCH, failure.code());
        assertEquals("lookup", failure.diagnostic().invocation().operation());
        assertTrue(
                replay.unconsumed().stream()
                        .anyMatch(d -> d.invocation().operation().equals("lookup")));
        assertEquals(
                List.of(MODEL_REQUEST, MODEL_RESPONSE),
                replay.events().stream().map(ExecutionEvent::kind).toList());
        assertThrowsExactly(IllegalStateException.class, replay::verifyComplete);
    }

    @Test
    void checksTheSameContractsOnCapturedAndReplayedLookups() {
        var rules =
                of(
                        require("lookup", tool("lookup_customer")),
                        allowTools("approved", Set.of("lookup_customer")),
                        atMost("turns", modelCalls(), 2),
                        atMost("lookups", toolCalls(), 1),
                        arguments(
                                "customer-id",
                                "lookup_customer",
                                "/customerId",
                                "{\"const\":\"42\"}"),
                        noToolErrors("tool-errors"));
        var captured = rules.evaluate(run(FULL).events());
        assertEquals(6, captured.size());
        for (var result : captured) assertEquals(ContractResult.Status.PASSED, result.status());

        var store = new RecordingStore(Path.of("src/test/resources/fixtures"), "lookup", FULL);
        var replay = offline(store, "contracts");
        replayLookup(replay);
        assertEquals(captured, rules.evaluate(replay.events()));
        assertEquals(captured, rules.evaluate(store.load("example").events()));
    }

    @Test
    void replaysCommittedLookupWithoutAProviderOrToolImplementation() {
        var store = new RecordingStore(Path.of("src/test/resources/fixtures"), "lookup", FULL);
        var replay = offline(store, "offline");
        var model = replay.model(() -> Operation.positional("model-turn"));
        var tool = replay.tool(() -> Operation.once("lookup"));
        assertEquals("Customer 42", assistant(model, tool).answer("Find a customer"));
        replay.verifyComplete();
        assertTrue(replay.warnings().isEmpty());
        var expected = store.load("example").events();
        var actual = replay.events();
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            assertEquals(ExecutionEvent.Provenance.RECORDED, actual.get(i).provenance());
            assertEquals(expected.get(i).kind(), actual.get(i).kind());
            assertEquals(expected.get(i).payload(), actual.get(i).payload());
        }
    }

    @Test
    void reportedToolErrorWithPrivateContentStopsReplayBeforeAiServicesStarts(@TempDir Path root) {
        var policy = policy(EnumSet.allOf(Category.class));
        var capture = new LangChain4jCapture("lookup", "original", policy);
        var model = capture.model(new ScriptedModel(), STUBBED, () -> Operation.positional("turn"));
        var error =
                contextTool(
                        request ->
                                ToolExecutionResult.builder()
                                        .isError(true)
                                        .resultText("private tool details")
                                        .build());
        var tool = capture.tool(error, STUBBED, () -> Operation.once("lookup"));
        assertEquals("Recovered", assistant(model, tool).answer("Find a customer"));
        var recording = capture.save(root, "reported", SUCCEEDED, INLINE);
        assertEquals(6, recording.events().size());
        assertEquals(TOOL_ERROR, recording.events().get(3).kind());
        for (var event : recording.events())
            assertFalse(EventJson.write(event).contains("private tool details"));
        var store = new RecordingStore(root, "lookup", policy);
        var failure =
                assertThrows(
                        RecordingException.class,
                        () -> new LangChain4jReplay(store, "reported", "offline"));
        assertEquals(RecordingException.Code.RECORDING_PAYLOAD_UNAVAILABLE, failure.code());
        assertEquals(4, failure.eventNumber());
    }

    @Test
    void replaysLazyFailureThroughAiServicesWithoutAdditionalModelCall(@TempDir Path root) {
        var policy = policy(EnumSet.allOf(Category.class));
        var capture = new LangChain4jCapture("lookup", "original", policy);
        var model = capture.model(new ScriptedModel(), STUBBED, () -> Operation.positional("turn"));
        var failure = new IllegalStateException("private read failure");
        var lazy =
                contextTool(
                        request ->
                                ToolExecutionResult.builder()
                                        .resultTextSupplier(
                                                () -> {
                                                    throw failure;
                                                })
                                        .build());
        var tool = capture.tool(lazy, STUBBED, () -> Operation.once("lookup"));
        var original = assistant(model, tool);
        assertSame(
                failure,
                assertThrows(
                        IllegalStateException.class, () -> original.answer("Find a customer")));
        var recorded = capture.save(root, "lazy", ExecutionEvent.Outcome.FAILED, INLINE);
        assertEquals(4, recorded.events().size());
        var replay =
                new LangChain4jReplay(
                        new RecordingStore(root, "lookup", policy), "lazy", "offline");
        var turns = new AtomicInteger();
        var agent =
                assistant(
                        replay.model(
                                () -> {
                                    turns.incrementAndGet();
                                    return Operation.positional("turn");
                                }),
                        replay.tool(() -> Operation.once("lookup")));
        var observed =
                assertThrows(IllegalStateException.class, () -> agent.answer("Find a customer"));
        assertNull(observed.getMessage());
        assertEquals(1, turns.get());
        assertEquals(
                List.of(MODEL_REQUEST, MODEL_RESPONSE, TOOL_CALL, TOOL_ERROR),
                replay.events().stream().map(ExecutionEvent::kind).toList());
        replay.verifyComplete();
    }

    private enum LazyResult {
        SUCCESS,
        PERMANENT_FAILURE,
        TRANSIENT_FAILURE
    }

    private static ToolExecutor contextTool(
            Function<ToolExecutionRequest, ToolExecutionResult> result) {
        return contextTool((request, context) -> result.apply(request));
    }

    private static ToolExecutor contextTool(
            BiFunction<ToolExecutionRequest, InvocationContext, ToolExecutionResult> result) {
        return new ToolExecutor() {
            @Override
            public String execute(ToolExecutionRequest request, Object id) {
                return fail("Expected the context-aware executor");
            }

            @Override
            public ToolExecutionResult executeWithContext(
                    ToolExecutionRequest request, InvocationContext context) {
                return result.apply(request, context);
            }
        };
    }

    @ParameterizedTest
    @EnumSource(LazyResult.class)
    void capturePreservesLazySupplierBehaviourInAiServices(LazyResult behaviour) {
        for (var policy : Arrays.asList(null, CapturePolicy.metadataOnly(), FULL)) {
            var attempts = new AtomicInteger();
            var failure = new IllegalStateException("private supplier failure");
            ChatModel model = new ScriptedModel();
            var tool =
                    contextTool(
                            request ->
                                    ToolExecutionResult.builder()
                                            .resultTextSupplier(
                                                    () -> {
                                                        int attempt = attempts.incrementAndGet();
                                                        if (behaviour
                                                                        == LazyResult
                                                                                .PERMANENT_FAILURE
                                                                || (behaviour
                                                                                == LazyResult
                                                                                        .TRANSIENT_FAILURE
                                                                        && attempt == 1))
                                                            throw failure;
                                                        return "Customer 42";
                                                    })
                                            .build());
            LangChain4jCapture capture = null;
            if (policy != null) {
                capture = new LangChain4jCapture("lookup", "run-1", policy);
                model = capture.model(model, STUBBED, () -> Operation.positional("model-turn"));
                tool = capture.tool(tool, STUBBED, () -> Operation.once("lookup"));
            }
            var agent = assistant(model, tool);
            if (behaviour == LazyResult.SUCCESS) {
                assertEquals("Customer 42", agent.answer("Find a customer"));
            } else {
                assertSame(
                        failure,
                        assertThrows(
                                IllegalStateException.class,
                                () -> agent.answer("Find a customer")));
            }
            assertEquals(1, attempts.get());
            if (policy == FULL) {
                var event = capture.events().get(3);
                assertEquals(
                        behaviour == LazyResult.SUCCESS ? TOOL_RESULT : TOOL_ERROR, event.kind());
                assertFalse(EventJson.write(event).contains("private supplier failure"));
            }
        }
    }

    private static final class TwoLookups implements ChatModel {
        @Override
        public ChatResponse doChat(ChatRequest request) {
            var results =
                    request.messages().stream()
                            .filter(ToolExecutionResultMessage.class::isInstance)
                            .map(ToolExecutionResultMessage.class::cast)
                            .toList();
            if (results.isEmpty()) {
                var first =
                        ToolExecutionRequest.builder()
                                .name("lookup_customer")
                                .id("first")
                                .arguments("{\"customerId\":\"42\"}")
                                .build();
                var second =
                        first.toBuilder().id("second").arguments("{\"customerId\":\"43\"}").build();
                return ChatResponse.builder().aiMessage(AiMessage.from(first, second)).build();
            }
            assertEquals(2, results.size());
            var answer =
                    results.stream().anyMatch(result -> Boolean.TRUE.equals(result.isError()))
                            ? "tool error"
                            : results.getFirst().text() + "/" + results.getLast().text();
            return ChatResponse.builder().aiMessage(AiMessage.from(answer)).build();
        }
    }

    @ParameterizedTest
    @CsvSource({"true,true", "true,false", "false,true"})
    void sequentialSiblingsPreserveBothInvocations(
            boolean firstLazy, boolean secondLazy, @TempDir Path root) {
        for (var policy : Arrays.asList(null, CapturePolicy.metadataOnly(), FULL)) {
            var executions = new ArrayList<String>();
            var reads = new AtomicInteger();
            var tool =
                    contextTool(
                            request -> {
                                executions.add(request.id());
                                var result = ToolExecutionResult.builder();
                                if (request.id().equals("first") ? firstLazy : secondLazy) {
                                    return result.resultTextSupplier(
                                                    () -> {
                                                        reads.incrementAndGet();
                                                        return request.id();
                                                    })
                                            .build();
                                }
                                return result.resultText(request.id()).build();
                            });
            ChatModel model = new TwoLookups();
            LangChain4jCapture capture = null;
            if (policy != null) {
                capture = new LangChain4jCapture("lookup", "run-1", policy);
                model = capture.model(model, STUBBED, () -> Operation.positional("model-turn"));
                var keys = new ArrayDeque<>(List.of("primary", "secondary"));
                tool = capture.tool(tool, STUBBED, () -> Operation.keyed("lookup", keys.remove()));
            }
            assertEquals("first/second", assistant(model, tool).answer("Find two customers"));
            assertEquals(List.of("first", "second"), executions);
            assertEquals((firstLazy ? 1 : 0) + (secondLazy ? 1 : 0), reads.get());
            if (policy == null) continue;

            var saved = capture.save(root, policy == FULL ? "full" : "metadata", SUCCEEDED, INLINE);
            var events = saved.events();
            assertEquals(8, events.size());
            assertEquals(MODEL_REQUEST, events.get(6).kind());
            var tools = events.subList(2, 6);
            for (var key : List.of("primary", "secondary")) {
                var pair =
                        tools.stream()
                                .filter(e -> key.equals(e.invocation().occurrenceKey()))
                                .toList();
                assertEquals(
                        List.of(TOOL_CALL, TOOL_RESULT),
                        pair.stream().map(ExecutionEvent::kind).toList());
                var invocation = pair.getFirst().invocation();
                assertEquals(events.get(1).invocation().id(), invocation.parentId());
                assertEquals(invocation, pair.getLast().invocation());
                if (policy == FULL)
                    assertEquals(
                            new Scalar(key.equals("primary") ? "first" : "second"),
                            pair.getLast().payload());
            }
        }
    }

    @Test
    void publishingWaitsForEverySiblingEvenWhenResultsAreReadInReverse(@TempDir Path root) {
        var capture = new LangChain4jCapture("lookup", "run-1", FULL);
        var model = capture.model(new TwoLookups(), STUBBED, () -> Operation.once("turn"));
        var calls =
                model.chat(UserMessage.from("Find two customers"))
                        .aiMessage()
                        .toolExecutionRequests();
        var executor =
                contextTool(
                        request ->
                                ToolExecutionResult.builder()
                                        .resultTextSupplier(request::id)
                                        .build());
        var tool = capture.tool(executor, STUBBED, () -> Operation.positional("lookup"));
        var first = tool.executeWithContext(calls.getFirst(), null);
        var second = tool.executeWithContext(calls.getLast(), null);
        assertEquals("second", second.resultText());
        assertEquals("second", second.resultText());
        assertThrows(
                IllegalStateException.class,
                () -> capture.save(root, "pending", SUCCEEDED, INLINE));
        assertFalse(Files.exists(root.resolve("lookup/recordings/pending")));
        assertEquals("first", first.resultText());
        var events = capture.save(root, "complete", SUCCEEDED, INLINE).events();
        assertEquals(6, events.size());
        assertEquals(events.get(3).invocation(), events.get(4).invocation());
        assertEquals(events.get(2).invocation(), events.get(5).invocation());
        assertEquals(new Scalar("second"), events.get(4).payload());
        assertEquals(new Scalar("first"), events.get(5).payload());
    }

    @Test
    void swallowedSiblingRejectionCannotPublishAfterEarlierLazyResultIsRead(@TempDir Path root) {
        var capture = new LangChain4jCapture("lookup", "run-1", FULL);
        var script = new TwoLookups();
        var firstTurn = capture.model(script, STUBBED, () -> Operation.once("turn"));
        // Let the application handle the framework's error message even if capture is invalid.
        var model =
                new ChatModel() {
                    @Override
                    public ChatResponse doChat(ChatRequest request) {
                        return request.messages().getLast() instanceof ToolExecutionResultMessage
                                ? script.doChat(request)
                                : firstTurn.doChat(request);
                    }
                };
        var reads = new AtomicInteger();
        var tool =
                contextTool(
                        request ->
                                ToolExecutionResult.builder()
                                        .resultTextSupplier(
                                                () -> "value-" + reads.incrementAndGet())
                                        .build());
        // Both tools claim the same single-use operation, so capture must reject the second.
        var decorated = capture.tool(tool, STUBBED, () -> Operation.once("lookup"));
        assertEquals("tool error", assistant(model, decorated).answer("Find two customers"));
        assertEquals(1, reads.get());
        assertThrows(
                IllegalStateException.class,
                () -> capture.save(root, "invalid", SUCCEEDED, INLINE));
        assertFalse(Files.exists(root.resolve("lookup/recordings/invalid")));
    }

    @Test
    void nullLazyTextPreservesTheAiServicesFailure() {
        RuntimeException expected = null;
        for (var policy : Arrays.asList(null, CapturePolicy.metadataOnly(), FULL)) {
            ChatModel model = new ScriptedModel();
            var tool =
                    contextTool(
                            request ->
                                    ToolExecutionResult.builder()
                                            .resultTextSupplier(() -> null)
                                            .build());
            if (policy != null) {
                var capture = new LangChain4jCapture("lookup", "run-1", policy);
                model = capture.model(model, STUBBED, () -> Operation.positional("turn"));
                tool = capture.tool(tool, STUBBED, () -> Operation.once("lookup"));
            }
            var agent = assistant(model, tool);
            var observed =
                    assertThrows(RuntimeException.class, () -> agent.answer("Find a customer"));
            if (expected == null) expected = observed;
            assertEquals(expected.getClass(), observed.getClass());
            assertEquals(expected.getMessage(), observed.getMessage());
        }
    }

    @Test
    void recordsAndReloadsTheReferenceAgent() throws IOException {
        var capture = run(FULL);
        Path parent = Files.createDirectories(Path.of("target", "reference-fixtures"));
        Path root = Files.createTempDirectory(parent, "run-");
        var saved = capture.save(root, "example", SUCCEEDED, INLINE);
        var loaded =
                new RecordingStore(root, "lookup", FULL)
                        .forPromotion(
                                saved.recordingId(),
                                Set.of(MODEL_REQUEST, MODEL_RESPONSE, TOOL_CALL, TOOL_RESULT));
        assertEquals(saved, loaded);
        assertEquals(capture.events(), loaded.events());
        var events = loaded.events();
        var fixtures = new RecordingStore(Path.of("src/test/resources/fixtures"), "lookup", FULL);
        var example = fixtures.load("example");
        var matcher = fixtures.matcher("example");
        for (var event : events) {
            if (event.kind() == MODEL_REQUEST || event.kind() == TOOL_CALL) {
                var match = matcher.match(event);
                assertEquals(event.sequence(), match.recordedSequence());
                assertEquals(RequestMatcher.Comparison.EQUAL, match.comparison());
            }
        }
        assertEquals(example.requestFingerprints(), loaded.requestFingerprints());
        assertEquals(example.events().size(), events.size());
        for (int i = 0; i < events.size(); i++) {
            var expected = example.events().get(i);
            var actual = events.get(i);
            assertEquals(expected.kind(), actual.kind());
            assertEquals(expected.invocation(), actual.invocation());
            assertEquals(expected.target(), actual.target());
            assertEquals(expected.provenance(), actual.provenance());
            assertEquals(expected.payload(), actual.payload());
        }
        assertEquals(LOOKUP_EVENTS, events.stream().map(ExecutionEvent::kind).toList());
        assertEquals(Set.of(0L, 4L), loaded.requestFingerprints().keySet());
        for (int i = 0; i < events.size(); i += 2) {
            var opening = events.get(i);
            var outcome = events.get(i + 1);
            assertEquals(i, opening.sequence());
            assertEquals(i + 1, outcome.sequence());
            assertEquals(opening.invocation(), outcome.invocation());
            assertEquals(STUBBED, opening.provenance());
            assertEquals(STUBBED, outcome.provenance());
            assertNotNull(outcome.duration());
        }
        assertEquals(0, events.getFirst().invocation().position());
        assertEquals(1, events.get(4).invocation().position());
        assertEquals(events.get(1).invocation().id(), events.get(2).invocation().parentId());
        assertNotEquals("provider-call-7", events.get(2).invocation().id());
        assertEquals(
                new ObjectValue(Map.of("customerId", new Scalar("42")), Set.of()),
                events.get(2).payload());
        assertEquals(new Scalar("Customer 42"), events.get(3).payload());
        String response = EventJson.writePayload(events.get(1).payload());
        assertTrue(response.contains("provider-call-7"));
        assertTrue(response.contains("customerId"));
        assertTrue(EventJson.writePayload(events.get(4).payload()).contains("Customer 42"));
    }

    @Test
    void disabledArgumentsAreAbsentFromResponsesAndLaterPrompts(@TempDir Path root) {
        var capture =
                run(
                        policy(
                                Set.of(
                                        Category.MODEL_REQUEST,
                                        Category.MODEL_RESPONSE,
                                        Category.TOOL_RESULT)));
        var saved = capture.save(root, "no-arguments", SUCCEEDED, INLINE);
        assertEquals(Set.of(0L), saved.requestFingerprints().keySet());
        assertEquals(Availability.OMITTED, saved.events().get(2).payload().availability());
        for (int i : List.of(1, 4)) {
            var payload = saved.events().get(i).payload();
            assertEquals(Availability.PARTIAL, payload.availability());
            assertFalse(EventJson.writePayload(payload).contains("\"42\""));
        }
    }

    @Test
    void requestCaptureDoesNotIncludeExcludedHistory(@TempDir Path root) throws IOException {
        var capture = run(policy(Set.of(Category.MODEL_REQUEST)));
        assertEquals(Availability.PARTIAL, capture.events().get(4).payload().availability());
        var saved = capture.save(root, "limited", SUCCEEDED, EXTERNAL);
        assertEquals(Set.of(0L), saved.requestFingerprints().keySet());
        try (var files = Files.walk(root)) {
            for (var file : files.filter(Files::isRegularFile).toList()) {
                String bytes = Files.readString(file);
                assertFalse(bytes.contains("Customer 42"));
                assertFalse(bytes.contains("\"42\""));
                assertFalse(bytes.contains("provider-call-7"));
            }
        }
    }
}
