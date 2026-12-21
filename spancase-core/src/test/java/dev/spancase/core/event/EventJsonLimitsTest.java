package dev.spancase.core.event;

import static org.junit.jupiter.api.Assertions.*;

import dev.spancase.core.event.ExecutionEvent.Kind;
import dev.spancase.core.event.ExecutionEvent.Model;
import dev.spancase.core.event.ExecutionEvent.Provenance;
import dev.spancase.core.event.Payload.ArrayValue;
import dev.spancase.core.event.Payload.ObjectValue;
import dev.spancase.core.event.Payload.Scalar;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

class EventJsonLimitsTest {
    @Test
    void numericLimitCountsTheWholeToken() {
        String digits = "7".repeat(1000);
        roundTrip(new Scalar(new BigInteger(digits)));
        roundTrip(new Scalar(new BigDecimal("-0." + digits.substring(3))));
        rejectBoth(new Scalar(new BigInteger(digits + "7")), "{\"value\":" + digits + "7}");
        rejectBoth(new Scalar(new BigInteger("-" + digits)), "{\"value\":-" + digits + "}");
        // A non-canonical token can exceed the limit even if it normalises to a short number.
        rejectRead("{\"value\":1." + "0".repeat(999) + "}");
    }

    @Test
    void decimalScaleLimitsApplyAfterNormalisation() {
        roundTrip(new Scalar(new BigDecimal(BigInteger.ONE, -Integer.MAX_VALUE)));
        roundTrip(new Scalar(new BigDecimal(BigInteger.ONE, Integer.MAX_VALUE)));
        rejectBoth(
                new Scalar(new BigDecimal(BigInteger.ONE, Integer.MIN_VALUE)),
                "{\"value\":1E+2147483648}");
        rejectRead("{\"value\":10E+2147483647}");
    }

    @Test
    void extremeScaleWithLongSignificandIsRejectedBeforeWriting() {
        var digits = new BigInteger("7".repeat(487));
        roundTrip(new Scalar(new BigDecimal(digits, Integer.MIN_VALUE + 1)));
        var unsupported = new BigDecimal(digits, Integer.MIN_VALUE);
        rejectBoth(new Scalar(unsupported), "{\"value\":" + unsupported + "}");
    }

    @Test
    void propertyLimitCountsDecodedNames() {
        String key = "k".repeat(50_000);
        roundTrip(new ObjectValue(Map.of(key, new Scalar(null)), Set.of()));
        rejectBoth(
                new ObjectValue(Map.of(key + "k", new Scalar(null)), Set.of()),
                "{\"fields\":{\"" + key + "k\":{\"value\":null}}}");
    }

    @Test
    void stringLimitCoversEscapedTextAndMetadata() {
        String text = "x".repeat(999_999) + "\n";
        roundTrip(new Scalar(text));
        String oversized = "x".repeat(1_000_001);
        rejectBoth(new Scalar(oversized), "{\"value\":\"" + oversized + "\"}");
        var event = event(new Scalar(null), oversized);
        reject(() -> EventJson.write(event));
        String json = EventJson.write(event(new Scalar(null), "demo"));
        reject(() -> read(json.replace("demo", oversized)));
    }

    @Test
    void depthCountsEventAndPayloadWrappersIncludingEmptyContainers() {
        // Event + 63 pairs of wrapper and items + scalar wrapper = 128.
        Payload allowed = new Scalar(null);
        Payload tooDeep = new ArrayValue(List.of());
        for (int i = 0; i < 63; i++) {
            allowed = new ArrayValue(List.of(allowed));
            tooDeep = new ArrayValue(List.of(tooDeep));
        }
        roundTrip(allowed);
        rejectBoth(tooDeep, "{\"items\":[".repeat(63) + "{\"items\":[]}" + "]}".repeat(63));
    }

    @Test
    void deepInMemoryInputIsRejectedBeforeRecursiveTreeConstructionOverflows() {
        Payload nested = new Scalar(null);
        for (int i = 0; i < 10_000; i++) nested = new ArrayValue(List.of(nested));
        var event = event(nested, "demo");
        reject(() -> EventJson.write(event));
    }

    private static ExecutionEvent event(Payload payload, String scenario) {
        return new ExecutionEvent(
                scenario,
                "run",
                "e1",
                1,
                new Invocation("m", null, "turn", null, null, 0),
                Kind.MODEL_RESPONSE,
                Provenance.LIVE,
                new Model(null, null),
                Instant.EPOCH,
                null,
                null,
                payload);
    }

    private static void roundTrip(Payload payload) {
        var event = event(payload, "demo");
        String json = EventJson.write(event);
        var restored = read(json);
        assertEquals(event, restored);
        assertEquals(json, EventJson.write(restored));
    }

    private static ExecutionEvent read(String json) {
        return EventJson.read(json, EventJson.CURRENT_VERSION, Set.of());
    }

    private static void rejectBoth(Payload payload, String rawPayload) {
        reject(() -> EventJson.write(event(payload, "demo")));
        rejectRead(rawPayload);
    }

    private static void rejectRead(String rawPayload) {
        String template = EventJson.write(event(new Scalar(null), "demo"));
        reject(() -> read(template.replace("{\"value\":null}", rawPayload)));
    }

    private static void reject(Executable action) {
        var error = assertThrows(IllegalArgumentException.class, action);
        assertEquals("RECORDING_INVALID: event exceeds JSON codec limits", error.getMessage());
        assertNull(error.getCause());
    }
}
