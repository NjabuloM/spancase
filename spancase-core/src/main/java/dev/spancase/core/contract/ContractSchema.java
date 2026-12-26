package dev.spancase.core.contract;

import static com.networknt.schema.SpecificationVersion.DRAFT_2020_12;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.networknt.schema.OutputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import dev.spancase.core.event.EventJson;
import dev.spancase.core.event.Payload;
import dev.spancase.core.event.Payload.*;

/** Resolve the required evidence before passing any value to the JSON Schema engine. */
final class ContractSchema {
    enum Check {
        VALID,
        INVALID,
        UNAVAILABLE
    }

    private static final JsonMapper JSON =
            JsonMapper.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .enable(JsonNodeFeature.WRITE_PROPERTIES_SORTED)
                    .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .build();
    // The validator bundles the official meta-schema. User schemas get a separate registry
    // with all external loading disabled, including file and classpath resources.
    private static final Schema META =
            SchemaRegistry.withDefaultDialect(DRAFT_2020_12)
                    .getSchema(SchemaLocation.of(DRAFT_2020_12.getDialectId()));

    private final JsonPointer pointer;
    private final Schema schema;
    private final String canonical;

    String definition() {
        return canonical;
    }

    ContractSchema(String path, String definition) {
        try {
            if (path.matches("(?s).*~(?![01]).*")) throw new IllegalArgumentException();
            pointer = JsonPointer.compile(path);
            var node = JSON.readTree(definition);
            if (node == null
                    || (!node.isBoolean() && !node.isObject())
                    || (node.has("$schema")
                            && !DRAFT_2020_12
                                    .getDialectId()
                                    .equals(node.get("$schema").textValue()))
                    || !META.validate(node, OutputFormat.BOOLEAN))
                throw new IllegalArgumentException();
            canonical = JSON.writeValueAsString(node);
            var registry =
                    SchemaRegistry.withDialect(
                            NumericKeyword.DIALECT,
                            builder ->
                                    builder.schemaLoader(
                                            loader ->
                                                    loader.fetchRemoteResources(false)
                                                            .block(iri -> true)));
            schema = registry.getSchema(node);
            schema.initializeValidators();
        } catch (JsonProcessingException | RuntimeException | StackOverflowError invalid) {
            throw new IllegalArgumentException("Invalid contract JSON Pointer or JSON Schema");
        }
    }

    Check check(Payload value) {
        for (var path = pointer; !path.matches(); path = path.tail()) {
            switch (value) {
                case ObjectValue object -> {
                    value = object.fields().get(path.getMatchingProperty());
                    if (value == null)
                        return object.withheld().isEmpty() ? Check.INVALID : Check.UNAVAILABLE;
                }
                case ArrayValue array -> {
                    int index = path.getMatchingIndex();
                    if (index < 0 || index >= array.items().size()) return Check.INVALID;
                    value = array.items().get(index);
                }
                case Redacted ignored -> {
                    return Check.UNAVAILABLE;
                }
                case Omitted ignored -> {
                    return Check.UNAVAILABLE;
                }
                case Scalar ignored -> {
                    return Check.INVALID;
                }
            }
        }
        if (value.availability() != Availability.CAPTURED) return Check.UNAVAILABLE;
        try {
            var instance = JSON.readTree(EventJson.writeValue(value));
            return schema.validate(instance, OutputFormat.BOOLEAN) ? Check.VALID : Check.INVALID;
        } catch (JsonProcessingException | RuntimeException | StackOverflowError invalid) {
            // Parser and validator exceptions can contain schema literals or observed data.
            throw new IllegalStateException("Contract schema evaluation failed");
        }
    }
}
