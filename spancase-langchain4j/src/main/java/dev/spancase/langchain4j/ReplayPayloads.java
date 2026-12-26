package dev.spancase.langchain4j;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.spancase.core.event.*;
import dev.spancase.core.event.Payload.*;
import dev.spancase.core.recording.ReplaySession;
import java.util.*;
import java.util.function.Supplier;

/** Decode all required framework values before allowing any substitution. */
final class ReplayPayloads {
    private final Map<Long, ChatResponse> models = new HashMap<>();
    private final Map<Long, String> results = new HashMap<>();
    private final Map<Long, Supplier<RuntimeException>> failures = new HashMap<>();
    private final Set<Long> readFailures = new HashSet<>();

    ReplayPayloads(ReplaySession session) {
        var pending = new HashMap<String, List<ToolExecutionRequest>>();
        for (var event : session.recording().events()) {
            if (!session.plan().replays(event.kind())) continue;
            var id = event.invocation();
            var payload = event.payload();
            long sequence = event.sequence();
            try {
                switch (event.kind()) {
                    case MODEL_RESPONSE -> {
                        var response = response(payload);
                        models.put(sequence, response);
                        pending.put(
                                id.id(),
                                new ArrayList<>(response.aiMessage().toolExecutionRequests()));
                    }
                    case TOOL_CALL -> {
                        if (!(payload instanceof ObjectValue)) throw invalid();
                        // Correlate each logical call once. Retries use the same parent and
                        // address.
                        if (session.plan().replays(ExecutionEvent.Kind.MODEL_RESPONSE)
                                && id.attempt() == 0) {
                            var calls = pending.get(id.parentId());
                            String name = ((ExecutionEvent.Tool) event.target()).name();
                            String arguments = EventJson.writeValue(payload);
                            var matches =
                                    calls.stream()
                                            .filter(
                                                    c ->
                                                            name.equals(c.name())
                                                                    && arguments.equals(
                                                                            c.arguments()))
                                            .toList();
                            if (matches.size() != 1) throw new CorrelationFailure();
                            calls.remove(matches.getFirst());
                        }
                    }
                    case TOOL_RESULT -> results.put(sequence, result(payload));
                    case MODEL_ERROR ->
                            failures.put(
                                    sequence,
                                    failure(text(fields(payload, "failureType"), "failureType")));
                    case TOOL_ERROR -> {
                        // Legacy failures lack timing evidence. Guessing can change the
                        // control flow of AI Services, so reject them during preflight.
                        var fields = fields(payload, "failureType", "failureStage");
                        var stage =
                                ChatPayloads.ToolFailureStage.valueOf(text(fields, "failureStage"));
                        if (stage == ChatPayloads.ToolFailureStage.RESULT_READ)
                            readFailures.add(sequence);
                        failures.put(sequence, failure(text(fields, "failureType")));
                    }
                    case MODEL_REQUEST, FINAL_OUTPUT -> {}
                }
            } catch (CorrelationFailure ambiguous) {
                throw new IllegalStateException("REPLAY_TOOL_ID_UNRESOLVED sequence=" + sequence);
            } catch (RuntimeException malformed) {
                // Framework validation messages can include fixture values.
                throw new IllegalStateException(
                        "REPLAY_INCOMPATIBLE_PAYLOAD kind="
                                + event.kind()
                                + " sequence="
                                + sequence);
            }
        }
    }

    ChatResponse model(long sequence) {
        return models.get(sequence);
    }

    String tool(long sequence) {
        return results.get(sequence);
    }

    boolean failsOnRead(long sequence) {
        return readFailures.contains(sequence);
    }

    RuntimeException exception(long sequence) {
        return failures.get(sequence).get();
    }

    private static ChatResponse response(Payload payload) {
        var fields = fields(payload, "message", "modelName", "finishReason");
        var message = fields(fields.get("message"), "role", "content", "toolCalls");
        if (!"assistant".equals(text(message, "role"))) throw invalid();
        var ai = AiMessage.builder();
        if (message.containsKey("content")) ai.text(text(message, "content"));
        if (message.containsKey("toolCalls")) {
            if (!(message.get("toolCalls") instanceof ArrayValue array) || array.items().isEmpty())
                throw invalid();
            var calls = new ArrayList<ToolExecutionRequest>();
            var ids = new HashSet<String>();
            for (var item : array.items()) {
                var call = fields(item, "name", "callId", "arguments");
                String id = optional(call, "callId");
                if (!ids.add(id)) throw new CorrelationFailure();
                if (!(call.get("arguments") instanceof ObjectValue arguments)) throw invalid();
                calls.add(
                        ToolExecutionRequest.builder()
                                .id(id)
                                .name(text(call, "name"))
                                .arguments(EventJson.writeValue(arguments))
                                .build());
            }
            ai.toolExecutionRequests(calls);
        } else if (!message.containsKey("content")) throw invalid();
        var response = ChatResponse.builder().aiMessage(ai.build());
        if (fields.containsKey("modelName")) response.modelName(text(fields, "modelName"));
        if (fields.containsKey("finishReason"))
            response.finishReason(FinishReason.valueOf(text(fields, "finishReason")));
        return response.build();
    }

    private static String result(Payload payload) {
        return switch (payload) {
            case Scalar scalar when scalar.value() == null || scalar.value() instanceof String ->
                    (String) scalar.value();
            case ObjectValue object -> EventJson.writeValue(object);
            case ArrayValue array -> EventJson.writeValue(array);
            default -> throw invalid();
        };
    }

    // Fixtures describe the observed type only. Never load a class named by a recording.
    private static Supplier<RuntimeException> failure(String type) {
        return switch (type) {
            case "IllegalArgumentException" -> IllegalArgumentException::new;
            case "IllegalStateException" -> IllegalStateException::new;
            case "UnsupportedOperationException" -> UnsupportedOperationException::new;
            case "RuntimeException" -> RuntimeException::new;
            case "NoSuchElementException" -> NoSuchElementException::new;
            default -> throw invalid();
        };
    }

    private static Map<String, Payload> fields(Payload payload, String... allowed) {
        if (!(payload instanceof ObjectValue object)
                || !Set.of(allowed).containsAll(object.fields().keySet())) throw invalid();
        return object.fields();
    }

    private static String optional(Map<String, Payload> fields, String key) {
        return fields.containsKey(key) ? text(fields, key) : null;
    }

    private static String text(Map<String, Payload> fields, String key) {
        if (fields.get(key) instanceof Scalar scalar && scalar.value() instanceof String value)
            return value;
        throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException();
    }

    private static final class CorrelationFailure extends IllegalArgumentException {}
}
