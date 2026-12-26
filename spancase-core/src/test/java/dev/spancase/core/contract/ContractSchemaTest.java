package dev.spancase.core.contract;

import static dev.spancase.core.contract.ContractResult.Code.*;
import static dev.spancase.core.contract.ContractResult.Status.*;
import static dev.spancase.core.contract.Contracts.*;
import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.event.ExecutionEvent.Provenance.LIVE;
import static org.junit.jupiter.api.Assertions.*;

import dev.spancase.core.event.*;
import dev.spancase.core.event.ExecutionEvent.Kind;
import dev.spancase.core.event.Payload.*;
import dev.spancase.core.recording.*;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class ContractSchemaTest {
    private static final String SCHEMA =
            """
            {
              "$schema":"https://json-schema.org/draft/2020-12/schema",
              "$defs":{"id":{"type":"string","pattern":"^[0-9]+$"}},
              "type":"object","required":["id"],
              "properties":{"id":{"$ref":"#/$defs/id"}},
              "additionalProperties":false
            }
            """;

    private static ExecutionEvent event(int n, Kind kind, Payload payload) {
        var tool = kind == TOOL_CALL;
        return new ExecutionEvent(
                "demo",
                "run",
                "e" + n,
                n,
                new Invocation(
                        "i" + n, tool ? "parent" : null, tool ? "find" : "answer", null, null, 0),
                kind,
                LIVE,
                tool ? new ExecutionEvent.Tool("lookup") : null,
                Instant.EPOCH,
                null,
                null,
                payload);
    }

    private static ExecutionEvent outputEvent(Payload value) {
        return event(7, FINAL_OUTPUT, value);
    }

    private static List<ContractResult.Status> statuses(
            Contracts contracts, ExecutionEvent... events) {
        return contracts.evaluate(List.of(events)).stream().map(ContractResult::status).toList();
    }

    @Test
    void checksAllArgumentsAndOnlyExplicitApplicationOutput() {
        var rules = of(arguments("ids", "lookup", SCHEMA), output("answer", SCHEMA));
        var good = EventJson.parseValue("{\"id\":\"42\"}");
        assertEquals(
                List.of(PASSED, PASSED),
                statuses(rules, event(1, TOOL_CALL, good), outputEvent(good)));
        var results =
                rules.evaluate(
                        List.of(
                                event(1, TOOL_CALL, good),
                                event(
                                        3,
                                        TOOL_CALL,
                                        EventJson.parseValue("{\"id\":\"private-input\"}")),
                                event(5, TOOL_CALL, EventJson.parseValue("{}")),
                                outputEvent(
                                        EventJson.parseValue(
                                                "{\"id\":\"42\",\"private-key\":true}"))));
        assertEquals(
                List.of(3L, 5L),
                results.getFirst().findings().stream()
                        .map(ContractResult.Finding::sequence)
                        .toList());
        assertEquals(ARGUMENT_SCHEMA_VIOLATION, results.getFirst().findings().getFirst().code());
        assertEquals(OUTPUT_SCHEMA_VIOLATION, results.getLast().findings().getFirst().code());
        assertFalse(results.toString().contains("private"));
        assertEquals(List.of(PASSED, NOT_EVALUATED), statuses(rules));
        assertEquals(
                List.of(PASSED, FAILED),
                statuses(rules, outputEvent(new Scalar("{\"id\":\"42\"}"))));
    }

    @Test
    void reevaluatesTheStoredEvidenceAfterALivePass(@TempDir Path root) {
        var policy =
                new CapturePolicy(
                        Set.of(CapturePolicy.Category.FINAL_OUTPUT),
                        Set.of("address", "country", "email"),
                        Map.of(),
                        Set.of("address.email"),
                        Map.of());
        var store = new RecordingStore(root, "demo", policy);
        var live =
                outputEvent(
                        EventJson.parseValue(
                                """
            {"address":{"country":"ZA","email":"private@example.org"}}
            """));
        var rules =
                of(
                        output("country", "/address/country", "{\"const\":\"ZA\"}"),
                        output("email", "/address/email", "{\"type\":\"string\"}"),
                        output("whole", "{\"type\":\"object\"}"));
        assertEquals(List.of(PASSED, PASSED, PASSED), statuses(rules, live));
        store.record(
                "candidate",
                "run",
                ExecutionEvent.Outcome.SUCCEEDED,
                List.of(live),
                RecordingStore.Storage.INLINE);
        var stored = store.load("candidate").events().getFirst();
        assertEquals(Availability.PARTIAL, stored.payload().availability());
        assertEquals(List.of(PASSED, NOT_EVALUATED, NOT_EVALUATED), statuses(rules, stored));
        var gap = rules.evaluate(List.of(stored)).get(1).findings().getFirst();
        assertEquals(CONTRACT_EVIDENCE_UNAVAILABLE, gap.code());
        assertEquals(ContractResult.EvidenceGap.INCOMPLETE_PAYLOAD, gap.gap());
        assertEquals(7L, gap.sequence());
        assertEquals(FINAL_OUTPUT, gap.kind());
        assertEquals(List.of(PASSED, PASSED, PASSED), statuses(rules, live));
    }

    @Test
    void distinguishesUnknownFieldsFromObservedAbsenceAndJsonNull() {
        var fields =
                Map.<String, Payload>of(
                        "a/b",
                        new ArrayValue(List.of(new Omitted("hidden"), new Scalar(null))),
                        "~",
                        new Redacted("private"));
        var rules =
                of(
                        output("null", "/a~1b/1", "{\"type\":\"null\"}"),
                        output("omitted", "/a~1b/0", "true"),
                        output("hidden", "/~0", "true"),
                        output("absent", "/unknown", "true"),
                        output("out-of-bounds", "/a~1b/2", "true"));
        assertEquals(
                List.of(PASSED, NOT_EVALUATED, NOT_EVALUATED, FAILED, FAILED),
                statuses(rules, outputEvent(new ObjectValue(fields, Set.of()))));
        assertEquals(
                List.of(PASSED, NOT_EVALUATED, NOT_EVALUATED, NOT_EVALUATED, FAILED),
                statuses(rules, outputEvent(new ObjectValue(fields, Set.of("unsafe-key")))));
    }

    @Test
    void validatesOnlyTheSelectedToolFieldEvenWhenSiblingsAreWithheld() {
        var address =
                new ObjectValue(
                        Map.of("country", new Scalar("ZA"), "email", new Redacted("hidden")),
                        Set.of());
        var call =
                event(
                        2,
                        TOOL_CALL,
                        new ObjectValue(Map.of("address", address), Set.of("unsafe-key")));
        var rules =
                of(
                        arguments("allowed", "lookup", "/address/country", "{\"const\":\"ZA\"}"),
                        arguments("wrong", "lookup", "/address/country", "{\"const\":\"US\"}"),
                        arguments("email", "lookup", "/address/email", "true"),
                        arguments("all", "lookup", "true"),
                        arguments("other", "unrelated", "false"));
        assertEquals(
                List.of(PASSED, FAILED, NOT_EVALUATED, NOT_EVALUATED, PASSED),
                statuses(rules, call));
    }

    @Test
    void keepsBothObservedViolationsAndGapsAcrossAttempts() {
        var rules = of(arguments("arg", "lookup", "/id", "{\"type\":\"integer\"}"));
        var events =
                List.of(
                        event(1, TOOL_CALL, new Redacted("private")),
                        event(4, TOOL_CALL, EventJson.parseValue("{\"id\":false}")));
        var result = rules.evaluate(events).getFirst();
        assertEquals(FAILED, result.status());
        assertEquals(
                List.of(NOT_EVALUATED, FAILED),
                result.findings().stream().map(ContractResult.Finding::status).toList());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "[]",
                "{bad-private",
                "{\"type\":\"private\"}",
                "{\"type\":\"integer\",\"type\":\"number\"}",
                "{\"$ref\":\"https://example.invalid/private\"}",
                "{\"$ref\":\"file:///private\"}",
                "{\"$ref\":\"classpath:private\"}",
                "{\"$ref\":\"classpath:draft/2020-12/schema\"}",
                "{\"$ref\":\"#/$defs/private\"}",
                "{\"$schema\":\"https://example.invalid/private\"}"
            })
    void rejectsInvalidOrExternalSchemasWithoutEchoingThem(String schema) {
        var failure = assertThrows(IllegalArgumentException.class, () -> output("valid", schema));
        assertFalse(failure.getMessage().contains("private"));
        assertNull(failure.getCause());
    }

    @Test
    void validatesNumbersWithoutRoundingToDouble() {
        var rules = of(output("price", "{\"maximum\":1.0000000000000000001}"));
        assertEquals(
                List.of(FAILED),
                statuses(rules, outputEvent(EventJson.parseValue("1.0000000000000000002"))));
    }

    @ParameterizedTest
    @CsvSource({
        "9007199254740993,2,FAILED",
        "9007199254740993,3,PASSED",
        "9007199254740995,5,PASSED",
        "99999999999999999,2,FAILED",
        "-9007199254740993,3,PASSED",
        "9.007199254740993e15,2,FAILED",
        "18446744073709551617,2,FAILED",
        "18014398509481986,9007199254740993,PASSED",
        "18014398509481984,9007199254740993,FAILED",
        "36893488147419103234,18446744073709551617,PASSED",
        "1.8014398509481986e16,9.007199254740993e15,PASSED"
    })
    void checksIntegerMultiplesExactlyForArgumentsAndOutput(
            String value, String divisor, ContractResult.Status expected) {
        var schema =
                """
                {"type":"integer","multipleOf":%s}
                """
                        .formatted(divisor);
        var rules =
                of(arguments("arguments", "lookup", "/n", schema), output("result", "/n", schema));
        var payload = EventJson.parseValue("{\"n\":" + value + "}");
        assertEquals(
                List.of(expected, expected),
                statuses(rules, event(2, TOOL_CALL, payload), outputEvent(payload)));
    }

    @Test
    void preservesMultipleOfSemanticsForFractionsAndNonNumbers() {
        var rules = of(output("quarter", "{\"multipleOf\":0.25}"));
        assertEquals(List.of(PASSED), statuses(rules, outputEvent(EventJson.parseValue("-1.25"))));
        assertEquals(List.of(FAILED), statuses(rules, outputEvent(EventJson.parseValue("1.26"))));
        assertEquals(List.of(PASSED), statuses(rules, outputEvent(new Scalar("text"))));
        assertEquals(List.of(PASSED), statuses(rules, outputEvent(new Scalar(null))));
        assertThrows(IllegalArgumentException.class, () -> output("zero", "{\"multipleOf\":0}"));
    }

    @Test
    void appliesMultipleOfInsideReferencedSchemasWithAnExplicitDialect() {
        var schema =
                """
                {"$schema":"https://json-schema.org/draft/2020-12/schema",
                 "$defs":{"even":{"type":"number","multipleOf":2}},
                 "properties":{"n":{"$ref":"#/$defs/even"}}}
                """;
        var rules = of(output("result", schema));
        assertEquals(
                List.of(FAILED),
                statuses(rules, outputEvent(EventJson.parseValue("{\"n\":9007199254740993}"))));
        assertEquals(
                List.of(PASSED),
                statuses(rules, outputEvent(EventJson.parseValue("{\"n\":9007199254740994}"))));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "minLength",
                "maxLength",
                "minItems",
                "maxItems",
                "minProperties",
                "maxProperties",
                "minContains",
                "maxContains"
            })
    void rejectsUnsupportedSchemaSizeConstraints(String keyword) {
        var schema =
                """
                {"properties":{"private-field":{"%s":2147483648}}}
                """
                        .formatted(keyword);
        var error = assertThrows(IllegalArgumentException.class, () -> output("size", schema));
        assertFalse(error.getMessage().contains("private-field"));
        assertNull(error.getCause());
    }

    @Test
    void enforcesSupportedBoundsInsideSchemas() {
        var schema =
                """
                {"minProperties":1,"maxProperties":1,"properties":{"items":{
                  "minItems":2,"maxItems":3,"minContains":1,"maxContains":1,
                  "contains":{"type":"string","minLength":2,"maxLength":3}
                }}}
                """;
        var rules = of(output("bounds", schema));
        assertEquals(
                List.of(PASSED),
                statuses(rules, outputEvent(EventJson.parseValue("{\"items\":[\"hi\",0]}"))));
        for (String invalid :
                List.of(
                        "{}",
                        "{\"items\":[\"ok\"]}",
                        "{\"items\":[\"ok\",0,0,0]}",
                        "{\"items\":[\"a\",\"long\"]}",
                        "{\"items\":[\"hi\",\"yes\"]}",
                        "{\"items\":[\"ok\",0],\"other\":1}")) {
            assertEquals(
                    List.of(FAILED), statuses(rules, outputEvent(EventJson.parseValue(invalid))));
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"$defs\":{\"unused\":{\"minLength\":2147483648}}}",
                "{\"anyOf\":[true,{\"maxProperties\":2.147483648e9}]}",
                "{\"minItems\":18446744073709551617}"
            })
    void rejectsOversizedLimitsRegardlessOfRepresentationOrSchemaBranch(String schema) {
        assertThrows(IllegalArgumentException.class, () -> output("bounds", schema));
    }

    @Test
    void boundsOnlySchemaKeywordsAndPreservesDataNamedLikeKeywords() {
        var schema =
                """
                {"maxProperties":2147483647,"properties":{"minLength":{"const":{"maxItems":2147483648}}}}
                """;
        var data = EventJson.parseValue("{\"minLength\":{\"maxItems\":2147483648}}");
        assertEquals(List.of(PASSED), statuses(of(output("bounds", schema)), outputEvent(data)));
    }
}
