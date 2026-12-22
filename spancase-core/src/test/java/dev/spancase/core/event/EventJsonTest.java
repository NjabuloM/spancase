package dev.spancase.core.event;

import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.event.ExecutionEvent.Provenance.*;
import static dev.spancase.core.event.Payload.Availability.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.spancase.core.event.ExecutionEvent.Kind;
import dev.spancase.core.event.ExecutionEvent.Model;
import dev.spancase.core.event.ExecutionEvent.Provenance;
import dev.spancase.core.event.ExecutionEvent.Target;
import dev.spancase.core.event.ExecutionEvent.Tool;
import dev.spancase.core.event.ExecutionEvent.Trace;
import dev.spancase.core.event.Payload.ArrayValue;
import dev.spancase.core.event.Payload.ObjectValue;
import dev.spancase.core.event.Payload.Omitted;
import dev.spancase.core.event.Payload.Redacted;
import dev.spancase.core.event.Payload.Scalar;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class EventJsonTest {
    @Test
    void plainJsonFromAdaptersTreatsControlNamesAsDataAndRejectsAmbiguity() {
        var value = EventJson.parseValue("{\"omitted\":[null,true,0.123456789012345678901]}");
        var decimal = new Scalar(new BigDecimal("0.123456789012345678901"));
        var items = new ArrayValue(List.of(new Scalar(null), new Scalar(true), decimal));
        assertEquals(new ObjectValue(Map.of("omitted", items), Set.of()), value);
        for (var invalid : List.of("", "{\"x\":1,\"x\":2}", "{} {}", "private")) {
            var error =
                    assertThrows(
                            EventJson.CodecException.class, () -> EventJson.parseValue(invalid));
            assertNull(error.getCause());
            assertFalse(error.getMessage().contains("private"));
        }
    }

    private static final Invocation TURN = new Invocation("m", null, "turn", "lookup", null, 0);
    private static final Model MODEL = new Model("example", "small");
    private static final Tool TOOL = new Tool("lookup");
    private static final String EXPECTED =
            """
            {"attempt":0,"eventId":"e1","executionId":"run","invocationId":"m","kind":"MODEL_REQUEST","model":"small","occurrenceKey":"lookup","operation":"turn","outcome":"STARTED","payload":{"fields":{"a":{"value":null},"z":{"value":1.25}},"withheld":["a","b"]},"provenance":"LIVE","provider":"example","scenarioId":"demo","sequence":1,"timestamp":"1970-01-01T00:00:00Z"}""";

    @Test
    void canonicalJsonSortsAllKeysAndReasonsAndNormalisesDecimals() {
        var payload =
                new ObjectValue(
                        Map.of("z", new Scalar(new BigDecimal("1.2500")), "a", new Scalar(null)),
                        Set.of("b", "a"));
        var request =
                new ExecutionEvent(
                        "demo",
                        "run",
                        "e1",
                        1,
                        TURN,
                        MODEL_REQUEST,
                        LIVE,
                        MODEL,
                        Instant.EPOCH,
                        null,
                        null,
                        payload);
        assertEquals(EXPECTED, EventJson.write(request));
        assertEquals(request, read(EXPECTED));
        assertEquals(EXPECTED, EventJson.write(read(EXPECTED)));
    }

    @Test
    void modelRetryAndChildToolKeepTheirIdentityAcrossEveryBoundary() {
        var retry = new Invocation("m", null, "turn", "lookup", null, 1);
        var child = new Invocation("t", "m", "find", null, 0, 0);
        var childRetry = new Invocation("t", "m", "find", null, 0, 1);
        var args = new ObjectValue(Map.of("n", new Scalar(9007199254740993L)), Set.of());
        var failure = new ObjectValue(Map.of("code", new Scalar("TIMEOUT")), Set.of());
        var events =
                List.of(
                        event(0, TURN, MODEL_REQUEST, RECORDED, MODEL, new Omitted("disabled")),
                        event(1, TURN, MODEL_ERROR, RECORDED, MODEL, failure),
                        event(2, retry, MODEL_REQUEST, RECORDED, MODEL, new Scalar("a\r\nb🌱")),
                        event(3, retry, MODEL_RESPONSE, RECORDED, MODEL, args),
                        event(4, child, TOOL_CALL, STUBBED, TOOL, args),
                        event(5, child, TOOL_ERROR, STUBBED, TOOL, failure),
                        event(6, childRetry, TOOL_CALL, STUBBED, TOOL, args),
                        event(7, childRetry, TOOL_RESULT, STUBBED, TOOL, new Scalar(true)),
                        event(
                                8,
                                new Invocation("f", null, "output", null, null, 0),
                                FINAL_OUTPUT,
                                LIVE,
                                null,
                                new Scalar("done")));
        for (ExecutionEvent event : events) {
            String json = EventJson.write(event);
            assertFalse(json.contains("\n"));
            assertFalse(json.contains("\r"));
            assertFalse(json.contains("PASSED"));
            assertFalse(json.contains("verification"));
            assertEquals(event, read(json));
        }
    }

    @ParameterizedTest
    @EnumSource(
            value = Kind.class,
            names = {"TOOL_CALL", "TOOL_RESULT", "TOOL_ERROR"})
    void toolEventsRequireAParentAtConstructionAndOnRead(Kind kind) {
        var orphan = new Invocation("t", null, "find", null, null, 0);
        var child = new Invocation("t", "m", "find", null, null, 0);
        var payload = new Omitted("disabled");
        assertThrows(
                IllegalArgumentException.class, () -> event(1, orphan, kind, LIVE, TOOL, payload));

        var valid = event(1, child, kind, LIVE, TOOL, payload);
        String json = EventJson.write(valid);
        assertEquals(valid, read(json));
        String missingParent = json.replace("\"parentInvocationId\":\"m\",", "");
        var error = assertThrows(IllegalArgumentException.class, () -> read(missingParent));
        assertTrue(error.getMessage().startsWith("RECORDING_INVALID"));
        assertNull(error.getCause());
    }

    @Test
    void unavailableValuesPreserveIndicesAndPartialAncestorsWithoutPersistedFlags() {
        var list =
                new ArrayValue(
                        List.of(
                                new Scalar(null),
                                new Omitted("disabled"),
                                new Redacted("email"),
                                new Scalar("ZA")));
        var payload = new ObjectValue(Map.of("list", list), Set.of());
        String encoded = EventJson.write(event(1, TURN, MODEL_RESPONSE, LIVE, MODEL, payload));
        assertFalse(encoded.contains("PARTIAL"));
        assertFalse(encoded.contains("availability"));
        var root = assertInstanceOf(ObjectValue.class, read(encoded).payload());
        assertEquals(PARTIAL, root.availability());
        var array = assertInstanceOf(ArrayValue.class, root.fields().get("list"));
        assertEquals(PARTIAL, array.availability());
        assertEquals(list.items(), array.items());
        assertEquals(
                List.of(CAPTURED, OMITTED, REDACTED, CAPTURED),
                array.items().stream().map(Payload::availability).toList());
    }

    @Test
    void withheldEntriesAloneMakeAllAncestorsPartial() {
        var hidden = new ObjectValue(Map.of(), Set.of("unsafe-key"));
        var parent = new ArrayValue(List.of(new ObjectValue(Map.of("nested", hidden), Set.of())));
        var decoded = read(EventJson.write(event(1, TURN, MODEL_RESPONSE, LIVE, MODEL, parent)));
        assertEquals(parent, decoded.payload());
        assertEquals(PARTIAL, decoded.payload().availability());
        assertEquals(
                CAPTURED,
                new ArrayValue(
                                List.of(
                                        new ObjectValue(Map.of(), Set.of()),
                                        new ArrayValue(List.of()),
                                        new Scalar(""),
                                        new Scalar(null)))
                        .availability());
    }

    @Test
    void payloadSnapshotsCannotChangeOrExposeFieldsThroughDiagnostics() {
        var items = new ArrayList<Payload>(List.of(new Scalar("private-value")));
        var fields = new HashMap<String, Payload>();
        fields.put("private-key", new ArrayValue(items));
        var reasons = new HashSet<>(Set.of("unsafe-key"));
        var payload = new ObjectValue(fields, reasons);
        var event = event(1, TURN, MODEL_RESPONSE, LIVE, MODEL, payload);
        String before = EventJson.write(event);

        items.clear();
        fields.clear();
        reasons.clear();
        assertEquals(before, EventJson.write(event));
        assertEquals(PARTIAL, payload.availability());
        assertThrows(UnsupportedOperationException.class, () -> payload.fields().clear());
        assertFalse(payload.toString().contains("private"));
        assertFalse(event.toString().contains("private"));
    }

    @Test
    void rejectInvalidIdentityOrValuesBeforeWriting() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new Invocation("m", "m", "turn", null, null, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new Invocation("m", null, "turn", null, null, -1));
        assertThrows(
                IllegalArgumentException.class,
                () -> new Invocation("m", null, "turn", "key", 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Scalar(Double.NaN));
        assertThrows(
                IllegalArgumentException.class,
                () -> new Scalar(String.valueOf(Character.MIN_SURROGATE)));
        assertThrows(
                IllegalArgumentException.class,
                () -> event(1, TURN, TOOL_RESULT, LIVE, MODEL, new Scalar(null)));
    }

    @Test
    void manifestGovernsCompatibilityAndOptionalFieldsAreIgnored() {
        String extended = EXPECTED.replaceFirst("\\{", "{\"future\":{\"x\":1},");
        assertEquals(read(EXPECTED), EventJson.read(extended, "1.2.3", Set.of()));
        for (String version : List.of("1", "1.0", "1.0.0-beta", "01.0.0", "1.0.0.0", "1.-1.0")) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> EventJson.checkCompatibility(version, Set.of()));
        }
        var major =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> EventJson.read(EXPECTED, "2.0.0", Set.of()));
        var feature =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> EventJson.read(extended, "1.2.3", Set.of("future")));
        assertTrue(major.getMessage().startsWith("RECORDING_SCHEMA_UNSUPPORTED"));
        assertTrue(feature.getMessage().startsWith("RECORDING_SCHEMA_UNSUPPORTED"));
    }

    @Test
    void rejectAmbiguousOrInvalidEventsWithoutExposingFixtureContent() {
        for (String bad :
                List.of(
                        EXPECTED + "{}",
                        EXPECTED.replace("STARTED", "SUCCEEDED"),
                        EXPECTED.replace("MODEL_REQUEST", "TOOL_CALL"),
                        EXPECTED.replace("LIVE", "private-text"),
                        EXPECTED.replace("\"sequence\":1", "\"sequence\":1.5"),
                        EXPECTED.replace("\"sequence\":1", "\"sequence\":-1"),
                        EXPECTED.replace("\"sequence\":1", "\"sequence\":9223372036854775808"),
                        EXPECTED.replace("\"attempt\":0", "\"attempt\":2147483648"),
                        EXPECTED.replace("\"attempt\":0", "\"position\":0,\"attempt\":0"),
                        EXPECTED.replace(
                                "\"attempt\":0", "\"schemaVersion\":\"2.0.0\",\"attempt\":0"),
                        EXPECTED.replace("\"attempt\":0", "\"requiredFeatures\":[],\"attempt\":0"),
                        EXPECTED.replace("\"eventId\":\"e1\",", ""),
                        EXPECTED.replace(
                                "\"value\":null",
                                "\"private-key\":0,\"private-key\":1,\"value\":true"),
                        EXPECTED.replace("\"value\":null", "\"redacted\":\"rule\",\"value\":null"),
                        EXPECTED.replace("\"value\":null", "\"value\":{}"),
                        EXPECTED.replace("\"value\":null", "\"omitted\":null"),
                        EXPECTED.replace(
                                "\"fields\":", "\"availability\":\"CAPTURED\",\"fields\":"))) {
            var error = assertThrows(IllegalArgumentException.class, () -> read(bad));
            assertTrue(error.getMessage().startsWith("RECORDING_INVALID"));
            assertFalse(error.getMessage().contains("private"));
            assertNull(error.getCause());
        }
    }

    private static ExecutionEvent event(
            int sequence,
            Invocation invocation,
            Kind kind,
            Provenance origin,
            Target target,
            Payload payload) {
        return new ExecutionEvent(
                "demo",
                "run",
                "e" + sequence,
                sequence,
                invocation,
                kind,
                origin,
                target,
                Instant.EPOCH,
                Duration.ofNanos(123),
                new Trace("trace", "span"),
                payload);
    }

    private static ExecutionEvent read(String json) {
        return EventJson.read(json, EventJson.CURRENT_VERSION, Set.of());
    }
}
