package dev.spancase.core.event;

import static dev.spancase.core.event.EventJson.invalid;
import static dev.spancase.core.event.EventJson.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.spancase.core.event.Payload.ArrayValue;
import dev.spancase.core.event.Payload.ObjectValue;
import dev.spancase.core.event.Payload.Omitted;
import dev.spancase.core.event.Payload.Redacted;
import dev.spancase.core.event.Payload.Scalar;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class PayloadJson {
    private static final List<String> FORMS =
            List.of("value", "fields", "items", "omitted", "redacted");

    private PayloadJson() {}

    static void write(ObjectNode node, Payload payload, int depth) {
        // Each retained container adds its fields/items node and a wrapper for each child.
        if (depth > EventJson.MAX_DEPTH
                || (depth == EventJson.MAX_DEPTH
                        && (payload instanceof ArrayValue || payload instanceof ObjectValue))) {
            throw EventJson.tooLarge();
        }
        switch (payload) {
            case Omitted omitted -> node.put("omitted", omitted.reason());
            case Redacted redacted -> node.put("redacted", redacted.ruleId());
            case Scalar scalar -> {
                switch (scalar.value()) {
                    case null -> node.putNull("value");
                    case String string -> node.put("value", string);
                    case Boolean flag -> node.put("value", flag);
                    case BigDecimal number -> node.put("value", number);
                    default -> throw invalid();
                }
            }
            case ArrayValue array -> {
                ArrayNode items = node.putArray("items");
                array.items().forEach(item -> write(items.addObject(), item, depth + 2));
            }
            case ObjectValue object -> {
                ObjectNode fields = node.putObject("fields");
                object.fields()
                        .forEach((name, child) -> write(fields.putObject(name), child, depth + 2));
                if (!object.withheld().isEmpty()) {
                    ArrayNode withheld = node.putArray("withheld");
                    object.withheld().stream().sorted().forEach(withheld::add);
                }
            }
        }
    }

    static boolean matchesReference(JsonNode node, String expected) {
        return node.isObject()
                && expected.equals(node.path("reference").textValue())
                && !node.has("availability")
                && !node.has("withheld")
                && FORMS.stream().noneMatch(node::has);
    }

    static Payload read(JsonNode node) {
        if (!node.isObject()
                || node.has("availability")
                || node.has("reference")
                || FORMS.stream().filter(node::has).count() != 1) {
            throw invalid();
        }
        if (node.has("fields")) {
            JsonNode fields = node.get("fields");
            if (!fields.isObject()) throw invalid();
            Map<String, Payload> values = new HashMap<>();
            fields.properties()
                    .forEach(entry -> values.put(entry.getKey(), read(entry.getValue())));
            Set<String> withheld = new HashSet<>();
            if (node.has("withheld")) {
                if (!node.get("withheld").isArray()) throw invalid();
                for (JsonNode reason : node.get("withheld")) {
                    if (!reason.isTextual() || !withheld.add(reason.textValue())) throw invalid();
                }
            }
            return new ObjectValue(values, withheld);
        }
        if (node.has("withheld")) throw invalid();
        if (node.has("items")) {
            if (!node.get("items").isArray()) throw invalid();
            List<Payload> values = new ArrayList<>();
            for (JsonNode item : node.get("items")) values.add(read(item));
            return new ArrayValue(values);
        }
        if (node.has("redacted")) return new Redacted(text(node, "redacted"));
        if (node.has("omitted")) return new Omitted(text(node, "omitted"));
        return scalar(node.get("value"));
    }

    static Payload value(JsonNode node) {
        if (node.isObject()) {
            Map<String, Payload> fields = new HashMap<>();
            node.properties().forEach(entry -> fields.put(entry.getKey(), value(entry.getValue())));
            return new ObjectValue(fields, Set.of());
        }
        if (node.isArray()) {
            List<Payload> items = new ArrayList<>();
            for (JsonNode item : node) items.add(value(item));
            return new ArrayValue(items);
        }
        return scalar(node);
    }

    private static Payload scalar(JsonNode value) {
        return switch (value.getNodeType()) {
            case NULL -> new Scalar(null);
            case STRING -> new Scalar(value.textValue());
            case BOOLEAN -> new Scalar(value.booleanValue());
            case NUMBER -> new Scalar(value.decimalValue());
            default -> throw invalid();
        };
    }
}
