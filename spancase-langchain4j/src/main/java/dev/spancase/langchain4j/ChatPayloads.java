package dev.spancase.langchain4j;

import static dev.spancase.core.event.ExecutionEvent.Kind.*;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.DefaultChatRequestParameters;
import dev.langchain4j.model.chat.request.json.*;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.spancase.core.event.EventJson;
import dev.spancase.core.event.ExecutionEvent.Kind;
import dev.spancase.core.event.Payload;
import dev.spancase.core.event.Payload.*;
import dev.spancase.core.recording.CapturePolicy;
import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Project only supported fields. Never serialise framework objects, arbitrary attributes or
 * exceptions.
 */
final class ChatPayloads {
    static final Omitted OMITTED = new Omitted("capture-disabled");
    static final Redacted WITHHELD = new Redacted("mandatory-v1");
    private final Predicate<Kind> include;

    ChatPayloads(CapturePolicy policy) {
        this(policy::captures);
    }

    private ChatPayloads(Predicate<Kind> include) {
        this.include = include;
    }

    /** The matcher applies the current read policy. Capture switches only govern new writes. */
    static ChatPayloads comparison() {
        return new ChatPayloads(kind -> true);
    }

    Payload request(ChatRequest request, boolean effective) {
        var fields = new HashMap<String, Payload>();
        fields.put("messages", array(request.messages(), this::message));
        if (request.toolSpecifications() != null && !request.toolSpecifications().isEmpty())
            fields.put("tools", array(request.toolSpecifications(), this::specification));
        put(fields, "modelName", request.modelName());
        put(fields, "temperature", request.temperature());
        put(fields, "topP", request.topP());
        put(fields, "topK", request.topK());
        put(fields, "frequencyPenalty", request.frequencyPenalty());
        put(fields, "presencePenalty", request.presencePenalty());
        // Keep token-shaped credential names blocked in arbitrary JSON maps.
        put(fields, "outputLimit", request.maxOutputTokens());
        if (request.stopSequences() != null && !request.stopSequences().isEmpty())
            fields.put("stopSequences", array(request.stopSequences(), Scalar::new));
        if (request.toolChoice() != null) put(fields, "toolChoice", request.toolChoice().name());
        var format = request.responseFormat();
        if (format != null) {
            put(fields, "responseFormat", format.type().name());
            if (format.jsonSchema() != null) {
                put(fields, "schemaName", format.jsonSchema().name());
                fields.put("schema", schema(format.jsonSchema().rootElement(), 0));
            }
        }
        // Unknown provider extensions and opaque chat overrides can change the effective
        // request. Preserve visible evidence but never fingerprint it as a complete input.
        boolean supported =
                effective && request.parameters().getClass() == DefaultChatRequestParameters.class;
        return new ObjectValue(fields, supported ? Set.of() : Set.of("withheld"));
    }

    private Payload specification(ToolSpecification tool) {
        var fields = new HashMap<String, Payload>();
        put(fields, "name", tool.name());
        put(fields, "description", tool.description());
        put(fields, "strict", tool.strict());
        if (tool.parameters() != null) fields.put("parameters", schema(tool.parameters(), 0));
        return new ObjectValue(fields, Set.of());
    }

    private Payload schema(JsonSchemaElement element, int depth) {
        if (depth > 20 || element == null) return WITHHELD;
        var fields = new HashMap<String, Payload>();
        put(fields, "description", element.description());
        switch (element) {
            case JsonObjectSchema object -> {
                put(fields, "type", "object");
                var properties = new HashMap<String, Payload>();
                object.properties()
                        .forEach((key, value) -> properties.put(key, schema(value, depth + 1)));
                fields.put("properties", new ObjectValue(properties, Set.of()));
                // Required names are dynamic keys too. Never copy them into an unfiltered string
                // list.
                if (object.required() != null && !object.required().isEmpty()) {
                    var required = new HashMap<String, Payload>();
                    object.required().forEach(key -> required.put(key, new Scalar(true)));
                    fields.put("required", new ObjectValue(required, Set.of()));
                }
                put(fields, "additionalProperties", object.additionalProperties());
                if (object.definitions() != null && !object.definitions().isEmpty())
                    fields.put("definitions", WITHHELD);
            }
            case JsonArraySchema array -> {
                put(fields, "type", "array");
                fields.put("items", schema(array.items(), depth + 1));
            }
            case JsonEnumSchema enumeration ->
                    fields.put("enum", array(enumeration.enumValues(), Scalar::new));
            case JsonStringSchema ignored -> put(fields, "type", "string");
            case JsonBooleanSchema ignored -> put(fields, "type", "boolean");
            case JsonNumberSchema ignored -> put(fields, "type", "number");
            case JsonIntegerSchema ignored -> put(fields, "type", "integer");
            default -> {
                return WITHHELD;
            }
        }
        return new ObjectValue(fields, Set.of());
    }

    Payload response(ChatResponse response) {
        var fields = new HashMap<String, Payload>();
        fields.put("message", message(response.aiMessage()));
        if (response.finishReason() != null)
            put(fields, "finishReason", response.finishReason().name());
        put(fields, "modelName", response.modelName());
        return new ObjectValue(fields, Set.of());
    }

    static Payload textResponse(String text) {
        var message =
                new ObjectValue(
                        Map.of("role", new Scalar("assistant"), "content", new Scalar(text)),
                        Set.of());
        return new ObjectValue(Map.of("message", message), Set.of());
    }

    private Payload message(ChatMessage message) {
        var fields = new HashMap<String, Payload>();
        switch (message) {
            case SystemMessage system -> {
                put(fields, "role", "system");
                put(fields, "content", system.text());
            }
            case UserMessage user -> {
                put(fields, "role", "user");
                put(fields, "name", user.name());
                fields.put("content", content(user.contents()));
            }
            case AiMessage ai -> {
                if (!include.test(MODEL_RESPONSE)) return OMITTED;
                put(fields, "role", "assistant");
                put(fields, "content", ai.text());
                if (ai.hasToolExecutionRequests())
                    fields.put(
                            "toolCalls",
                            include.test(TOOL_CALL)
                                    ? array(ai.toolExecutionRequests(), ChatPayloads::call)
                                    : OMITTED);
                if (ai.thinking() != null || !ai.images().isEmpty() || !ai.audios().isEmpty())
                    fields.put("unsupported", WITHHELD);
            }
            case ToolExecutionResultMessage result -> {
                if (!include.test(TOOL_RESULT)) return OMITTED;
                if (Boolean.TRUE.equals(result.isError())) return WITHHELD;
                put(fields, "role", "tool");
                put(fields, "callId", result.id());
                put(fields, "name", result.toolName());
                fields.put("content", result.hasSingleText() ? result(result.text()) : WITHHELD);
            }
            default -> {
                return WITHHELD;
            }
        }
        return new ObjectValue(fields, Set.of());
    }

    private static Payload content(List<Content> contents) {
        if (contents.size() == 1 && contents.getFirst() instanceof TextContent text)
            return new Scalar(text.text());
        return array(
                contents,
                item -> item instanceof TextContent text ? new Scalar(text.text()) : WITHHELD);
    }

    private static Payload call(ToolExecutionRequest call) {
        var fields = new HashMap<String, Payload>();
        put(fields, "callId", call.id());
        put(fields, "name", call.name());
        fields.put("arguments", arguments(call));
        return new ObjectValue(fields, Set.of());
    }

    static Payload arguments(ToolExecutionRequest request) {
        if (request.arguments() == null) return WITHHELD;
        try {
            var value = EventJson.parseValue(request.arguments());
            return value instanceof ObjectValue ? value : WITHHELD;
        } catch (EventJson.CodecException ignored) {
            return WITHHELD;
        }
    }

    static Payload result(List<Content> contents) {
        return contents.size() == 1 && contents.getFirst() instanceof TextContent text
                ? result(text.text())
                : WITHHELD;
    }

    static Payload result(String value) {
        if (value != null
                && (value.stripLeading().startsWith("{") || value.stripLeading().startsWith("["))) {
            try {
                return EventJson.parseValue(value);
            } catch (EventJson.CodecException ignored) {
                return WITHHELD;
            }
        }
        return new Scalar(value);
    }

    static Payload failure(String type) {
        return new ObjectValue(Map.of("failureType", new Scalar(type)), Set.of());
    }

    enum ToolFailureStage {
        EXECUTION,
        RESULT_READ
    }

    static Payload toolFailure(String type, ToolFailureStage stage) {
        return new ObjectValue(
                Map.of("failureType", new Scalar(type), "failureStage", new Scalar(stage.name())),
                Set.of());
    }

    static Payload reportedError() {
        // AI Services needs the original contents to build the next model message.
        // Keep the status observable without retaining or inventing private error text.
        return new ObjectValue(
                Map.of("failureType", new Scalar("ToolReportedError"), "content", WITHHELD),
                Set.of());
    }

    private static <T> ArrayValue array(List<T> values, Function<T, Payload> project) {
        return new ArrayValue(values.stream().map(project).toList());
    }

    private static void put(Map<String, Payload> fields, String key, Object value) {
        if (value != null)
            fields.put(
                    key,
                    new Scalar(
                            value instanceof Double number ? BigDecimal.valueOf(number) : value));
    }
}
