package dev.spancase.core.event;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.StreamWriteConstraints;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.fasterxml.jackson.core.util.JsonParserDelegate;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.spancase.core.event.ExecutionEvent.Kind;
import dev.spancase.core.event.ExecutionEvent.Model;
import dev.spancase.core.event.ExecutionEvent.Provenance;
import dev.spancase.core.event.ExecutionEvent.Target;
import dev.spancase.core.event.ExecutionEvent.Tool;
import dev.spancase.core.event.ExecutionEvent.Trace;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.regex.Pattern;

/** Canonical JSON for a single event. The bundle owns the schema version and JSONL framing. */
public final class EventJson {
    public static final String CURRENT_VERSION = "1.1.0";
    private static final Pattern VERSION =
            Pattern.compile("(?:0|[1-9][0-9]*)(?:\\.(?:0|[1-9][0-9]*)){2}");
    static final int MAX_DEPTH = 128;
    private static final StreamReadConstraints LIMITS =
            StreamReadConstraints.builder()
                    .maxNumberLength(1000)
                    .maxNameLength(50_000)
                    .maxStringLength(1_000_000)
                    .maxNestingDepth(MAX_DEPTH)
                    .build();
    private static final JsonMapper JSON =
            JsonMapper.builder(
                            JsonFactory.builder()
                                    .streamReadConstraints(LIMITS)
                                    .streamWriteConstraints(
                                            StreamWriteConstraints.builder()
                                                    .maxNestingDepth(MAX_DEPTH)
                                                    .build())
                                    .build())
                    .enable(JsonNodeFeature.WRITE_PROPERTIES_SORTED)
                    .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .build();

    private EventJson() {}

    public static String write(ExecutionEvent event) {
        return write(event, null);
    }

    /** Bundle writers supply the path of a separately sealed payload. */
    public static String write(ExecutionEvent event, String reference) {
        ObjectNode node = JSON.createObjectNode();
        node.put("scenarioId", event.scenarioId());
        node.put("executionId", event.executionId());
        node.put("eventId", event.eventId());
        node.put("sequence", event.sequence());
        node.put("kind", event.kind().name());
        node.put("outcome", event.outcome().name());
        node.put("provenance", event.provenance().name());
        node.put("timestamp", event.timestamp().toString());
        if (event.duration() != null) node.put("duration", event.duration().toString());
        if (event.trace() != null) {
            node.put("traceId", event.trace().traceId());
            if (event.trace().spanId() != null) node.put("spanId", event.trace().spanId());
        }

        Invocation invocation = event.invocation();
        node.put("invocationId", invocation.id());
        node.put("operation", invocation.operation());
        node.put("attempt", invocation.attempt());
        if (invocation.parentId() != null) node.put("parentInvocationId", invocation.parentId());
        if (invocation.occurrenceKey() != null)
            node.put("occurrenceKey", invocation.occurrenceKey());
        if (invocation.position() != null) node.put("position", invocation.position());

        switch (event.target()) {
            case Model model -> {
                if (model.provider() != null) node.put("provider", model.provider());
                if (model.name() != null) node.put("model", model.name());
                if (model.inputProfile() != null) node.put("inputProfile", model.inputProfile());
                if (model.metadataWithheld()) node.put("modelMetadataWithheld", true);
            }
            case Tool tool -> node.put("toolName", tool.name());
            case null -> {}
        }
        if (reference == null) PayloadJson.write(node.putObject("payload"), event.payload(), 2);
        else node.putObject("payload").put("reference", reference);
        return encode(node);
    }

    /** Same canonical form for inline content, external JSON and identity-profile comparisons. */
    public static String writePayload(Payload payload) {
        ObjectNode node = JSON.createObjectNode();
        PayloadJson.write(node, payload, 2);
        return encode(node);
    }

    /** Reconstruct ordinary JSON for a framework boundary, without evidence wrappers. */
    public static String writeValue(Payload payload) {
        return encode(value(payload, 1));
    }

    private static JsonNode value(Payload payload, int depth) {
        if (depth > MAX_DEPTH) throw tooLarge();
        return switch (payload) {
            case Payload.Scalar scalar -> JSON.valueToTree(scalar.value());
            case Payload.ArrayValue array -> {
                var items = JSON.createArrayNode();
                for (var item : array.items()) items.add(value(item, depth + 1));
                yield items;
            }
            case Payload.ObjectValue object -> {
                if (!object.withheld().isEmpty()) throw invalid();
                var fields = JSON.createObjectNode();
                object.fields().forEach((name, child) -> fields.set(name, value(child, depth + 1)));
                yield fields;
            }
            default -> throw invalid();
        };
    }

    private static String encode(JsonNode node) {
        // Check the tree directly, including metadata, without parsing the encoded JSON again.
        try (JsonParser tokens = node.traverse()) {
            while (tokens.nextToken() != null) {
                checkToken(tokens);
            }
            return JSON.writeValueAsString(node);
        } catch (StreamConstraintsException ignored) {
            throw tooLarge();
        } catch (IOException ignored) {
            throw invalid();
        }
    }

    private static void checkToken(JsonParser parser) throws IOException {
        switch (parser.currentToken()) {
            case FIELD_NAME -> LIMITS.validateNameLength(parser.currentName().length());
            case VALUE_STRING -> LIMITS.validateStringLength(parser.getTextLength());
            case VALUE_NUMBER_INT -> LIMITS.validateIntegerLength(parser.getTextLength());
            case VALUE_NUMBER_FLOAT -> {
                LIMITS.validateFPLength(parser.getTextLength());
                if (!hasSupportedScale(parser)) {
                    throw new StreamConstraintsException("Unsupported decimal scale");
                }
            }
            default -> {}
        }
    }

    private static boolean hasSupportedScale(JsonParser parser) throws IOException {
        try {
            // At the minimum scale, readability can depend on the significand length.
            return parser.getDecimalValue().stripTrailingZeros().scale() != Integer.MIN_VALUE;
        } catch (JsonProcessingException | NumberFormatException | ArithmeticException ignored) {
            // A valid numeric token can exceed the parser's range before we can inspect its scale.
            return false;
        }
    }

    // Check the full token before conversion can discard signs, punctuation or trailing zeroes.
    private static final class LimitedParser extends JsonParserDelegate {
        LimitedParser(JsonParser parser) {
            super(parser);
        }

        @Override
        public JsonToken nextToken() throws IOException {
            JsonToken token = super.nextToken();
            if (token != null) checkToken(this);
            return token;
        }
    }

    /** Check the manifest before interpreting the event. Version 1.0 has no required extensions. */
    public static void checkCompatibility(String schemaVersion, Set<String> requiredFeatures) {
        if (schemaVersion == null
                || !VERSION.matcher(schemaVersion).matches()
                || requiredFeatures == null) {
            throw new CodecException(
                    Problem.INVALID,
                    "RECORDING_INVALID: expected MAJOR.MINOR.PATCH and required features");
        }
        if (!schemaVersion.startsWith("1.") || !requiredFeatures.isEmpty()) {
            throw new CodecException(
                    Problem.UNSUPPORTED,
                    "RECORDING_SCHEMA_UNSUPPORTED: expected major 1 with no required extensions");
        }
    }

    public static ExecutionEvent read(
            String json, String schemaVersion, Set<String> requiredFeatures) {
        return read(json, schemaVersion, requiredFeatures, null, null);
    }

    /** Parse ordinary JSON from an adapter. All keys are data, including payload wrapper names. */
    public static Payload parseValue(String json) {
        try (JsonParser parser = new LimitedParser(JSON.createParser(json))) {
            return PayloadJson.value(JSON.readTree(parser));
        } catch (StreamConstraintsException ignored) {
            throw tooLarge();
        } catch (IOException | RuntimeException ignored) {
            throw invalid();
        }
    }

    public static Payload readPayload(String json) {
        try (JsonParser parser = new LimitedParser(JSON.createParser(json))) {
            Payload payload = PayloadJson.read(JSON.readTree(parser));
            writePayload(payload); // Enforce the same nesting budget as an inline payload.
            return payload;
        } catch (StreamConstraintsException ignored) {
            throw tooLarge();
        } catch (CodecException error) {
            throw error;
        } catch (IOException | RuntimeException ignored) {
            throw invalid();
        }
    }

    /** Hydrate only a reference that agrees with the verified manifest entry. */
    public static ExecutionEvent read(
            String json,
            String schemaVersion,
            Set<String> requiredFeatures,
            String reference,
            Payload external) {
        checkCompatibility(schemaVersion, requiredFeatures);
        try (JsonParser parser = new LimitedParser(JSON.createParser(json))) {
            JsonNode node = JSON.readTree(parser);
            if (!node.isObject() || node.has("schemaVersion") || node.has("requiredFeatures"))
                throw invalid();

            Invocation invocation =
                    new Invocation(
                            text(node, "invocationId"),
                            optional(node, "parentInvocationId"),
                            text(node, "operation"),
                            optional(node, "occurrenceKey"),
                            node.has("position")
                                    ? Math.toIntExact(integer(node, "position"))
                                    : null,
                            Math.toIntExact(integer(node, "attempt")));
            Kind kind = Kind.valueOf(text(node, "kind"));
            Trace trace =
                    node.has("traceId") || node.has("spanId")
                            ? new Trace(text(node, "traceId"), optional(node, "spanId"))
                            : null;
            JsonNode payload = node.path("payload");
            if (reference != null) {
                if (external == null || !PayloadJson.matchesReference(payload, reference))
                    throw invalid();
            } else if (external != null || payload.has("reference")) throw invalid();
            ExecutionEvent event =
                    new ExecutionEvent(
                            text(node, "scenarioId"),
                            text(node, "executionId"),
                            text(node, "eventId"),
                            integer(node, "sequence"),
                            invocation,
                            kind,
                            Provenance.valueOf(text(node, "provenance")),
                            target(node, kind),
                            Instant.parse(text(node, "timestamp")),
                            node.has("duration") ? Duration.parse(text(node, "duration")) : null,
                            trace,
                            reference == null ? PayloadJson.read(payload) : external);
            if (!event.outcome().name().equals(text(node, "outcome"))) throw invalid();
            return event;
        } catch (StreamConstraintsException ignored) {
            throw tooLarge();
        } catch (IOException | RuntimeException ignored) {
            // Parser, enum and date exceptions can contain arbitrary keys or values from the
            // fixture.
            throw invalid();
        }
    }

    private static Target target(JsonNode node, Kind kind) {
        boolean hasModel =
                node.has("model")
                        || node.has("provider")
                        || node.has("inputProfile")
                        || node.has("modelMetadataWithheld");
        if (node.has("toolName")) {
            if (hasModel) throw invalid();
            return new Tool(text(node, "toolName"));
        }
        if (kind == Kind.FINAL_OUTPUT && !hasModel) return null;
        if (node.has("modelMetadataWithheld") && !node.get("modelMetadataWithheld").isBoolean())
            throw invalid();
        return new Model(
                optional(node, "provider"),
                optional(node, "model"),
                optional(node, "inputProfile"),
                node.path("modelMetadataWithheld").asBoolean(false));
    }

    private static long integer(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong()) throw invalid();
        return value.longValue();
    }

    private static String optional(JsonNode node, String field) {
        return node.has(field) ? text(node, field) : null;
    }

    static String text(JsonNode node, String field) {
        if (!node.path(field).isTextual()) throw invalid();
        return node.get(field).textValue();
    }

    public enum Problem {
        INVALID,
        LIMIT_EXCEEDED,
        UNSUPPORTED
    }

    public static final class CodecException extends IllegalArgumentException {
        private final Problem problem;

        private CodecException(Problem problem, String message) {
            super(message);
            this.problem = problem;
        }

        public Problem problem() {
            return problem;
        }
    }

    static CodecException tooLarge() {
        return new CodecException(
                Problem.LIMIT_EXCEEDED, "RECORDING_INVALID: event exceeds JSON codec limits");
    }

    static CodecException invalid() {
        return new CodecException(
                Problem.INVALID, "RECORDING_INVALID: check event structure, metadata and payload");
    }
}
