package dev.spancase.langchain4j;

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
import dev.spancase.core.event.*;
import dev.spancase.core.event.Payload.*;
import dev.spancase.core.recording.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ReferenceAgentTest {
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
        @Override
        public ChatResponse doChat(ChatRequest request) {
            if (request.messages().getLast() instanceof ToolExecutionResultMessage result) {
                assertEquals("provider-call-7", result.id());
                return ChatResponse.builder().aiMessage(AiMessage.from(result.text())).build();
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
                .toolProvider(request -> ToolProviderResult.builder().add(spec, tool).build())
                .build();
    }

    private static LangChain4jCapture run(CapturePolicy policy) {
        var capture = new LangChain4jCapture("lookup", "run-1", policy);
        var model =
                capture.model(
                        new ScriptedModel(), STUBBED, () -> Operation.positional("model-turn"));
        var tool =
                capture.tool(
                        (request, memoryId) -> {
                            assertEquals("{\"customerId\":\"42\"}", request.arguments());
                            return "Customer 42";
                        },
                        STUBBED,
                        () -> Operation.once("lookup"));
        assertEquals("Customer 42", assistant(model, tool).answer("Find a customer"));
        return capture;
    }

    private enum LazyResult {
        SUCCESS,
        PERMANENT_FAILURE,
        TRANSIENT_FAILURE
    }

    private static ToolExecutor lazyTool(Supplier<String> text) {
        return new ToolExecutor() {
            @Override
            public String execute(ToolExecutionRequest request, Object id) {
                return fail("Expected the context-aware executor");
            }

            @Override
            public ToolExecutionResult executeWithContext(
                    ToolExecutionRequest request, InvocationContext context) {
                return ToolExecutionResult.builder().resultTextSupplier(text).build();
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
                    lazyTool(
                            () -> {
                                int attempt = attempts.incrementAndGet();
                                if (behaviour == LazyResult.PERMANENT_FAILURE
                                        || (behaviour == LazyResult.TRANSIENT_FAILURE
                                                && attempt == 1)) throw failure;
                                return "Customer 42";
                            });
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
        var example =
                new RecordingStore(Path.of("src/test/resources/fixtures"), "lookup", FULL)
                        .load("example");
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
        assertEquals(
                List.of(
                        MODEL_REQUEST,
                        MODEL_RESPONSE,
                        TOOL_CALL,
                        TOOL_RESULT,
                        MODEL_REQUEST,
                        MODEL_RESPONSE),
                events.stream().map(ExecutionEvent::kind).toList());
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
