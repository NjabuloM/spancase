package dev.spancase.core.recording;

import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.event.ExecutionEvent.Outcome.SUCCEEDED;
import static dev.spancase.core.event.Payload.Availability.*;
import static dev.spancase.core.recording.RecordingStore.Storage.*;
import static dev.spancase.core.recording.RequestMatcher.Code.*;
import static dev.spancase.core.recording.RequestMatcher.Comparison.*;
import static dev.spancase.core.recording.RequestMatcher.DriftPolicy.*;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.spancase.core.event.*;
import dev.spancase.core.event.ExecutionEvent.*;
import dev.spancase.core.event.Payload.*;
import dev.spancase.core.recording.RequestMatcher.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;

class RequestMatcherTest {
    private static final Model SMALL = new Model("provider", "small");
    private static final Tool FIND = new Tool("find");
    private static final Set<String> KEYS =
            Set.of("value", "items", "stamp", "id", "country", "amount");
    private static final CapturePolicy FULL =
            new CapturePolicy(
                    EnumSet.allOf(CapturePolicy.Category.class),
                    KEYS,
                    Map.of(),
                    Set.of(),
                    Map.of());
    private static final Payload QUESTION = new Scalar("private question");

    @TempDir Path root;

    private static ExecutionEvent event(
            int sequence, Kind kind, Invocation invocation, Target target, Payload payload) {
        return new ExecutionEvent(
                "demo",
                "recorded",
                "e" + sequence,
                sequence,
                invocation,
                kind,
                Provenance.STUBBED,
                target,
                Instant.EPOCH,
                null,
                null,
                payload);
    }

    private static Invocation turn(String id, String key, int attempt) {
        return new Invocation(id, null, "model", key, null, attempt);
    }

    private static Invocation child(String id, String parent) {
        return new Invocation(id, parent, "lookup", null, null, 0);
    }

    private static ExecutionEvent incoming(Invocation invocation, Target target, Payload payload) {
        return new ExecutionEvent(
                "demo",
                "live",
                "different",
                100,
                invocation,
                target instanceof Tool ? TOOL_CALL : MODEL_REQUEST,
                Provenance.LIVE,
                target,
                Instant.ofEpochSecond(30),
                null,
                null,
                payload);
    }

    private static ExecutionEvent request(Payload payload) {
        return incoming(turn("current", null, 0), SMALL, payload);
    }

    private static ExecutionEvent tool(Payload arguments) {
        return incoming(child("tool", "current"), FIND, arguments);
    }

    private RecordingStore save(Payload payload, Payload arguments) {
        var model = turn("m", null, 0);
        var lookup = child("t", "m");
        return save(
                List.of(
                        event(0, MODEL_REQUEST, model, SMALL, payload),
                        event(1, MODEL_RESPONSE, model, SMALL, new Scalar("answer")),
                        event(2, TOOL_CALL, lookup, FIND, arguments),
                        event(3, TOOL_RESULT, lookup, FIND, new Scalar("done"))));
    }

    private RecordingStore save(List<ExecutionEvent> events) {
        var store = new RecordingStore(root, "demo", FULL);
        store.record("one", "recorded", SUCCEEDED, events, EXTERNAL);
        return store;
    }

    private static Failure rejects(Code code, RequestMatcher matcher, ExecutionEvent request) {
        var error = assertThrows(Failure.class, () -> matcher.match(request));
        assertEquals(code, error.code());
        assertNull(error.getCause());
        assertFalse(error.getMessage().contains("private"));
        return error;
    }

    @Test
    void logicalKeysResolveReorderedParentsAndChildrenWithoutUsingPayloadOrSequence() {
        var a = turn("a", "first", 0);
        var b = turn("b", "second", 0);
        var ta = child("ta", "a");
        var tb = child("tb", "b");
        var args = EventJson.parseValue("{}");
        var store =
                save(
                        List.of(
                                event(0, MODEL_REQUEST, a, SMALL, QUESTION),
                                        event(1, MODEL_RESPONSE, a, SMALL, QUESTION),
                                event(2, TOOL_CALL, ta, FIND, args),
                                        event(3, TOOL_RESULT, ta, FIND, QUESTION),
                                event(4, MODEL_REQUEST, b, SMALL, new Scalar("other")),
                                        event(5, MODEL_RESPONSE, b, SMALL, QUESTION),
                                event(6, TOOL_CALL, tb, FIND, args),
                                        event(7, TOOL_RESULT, tb, FIND, QUESTION)));
        var matcher = store.matcher("one");
        rejects(REPLAY_UNMATCHED_INTERACTION, matcher, incoming(child("x", "a"), FIND, args));
        rejects(
                REPLAY_UNMATCHED_INTERACTION,
                matcher,
                incoming(turn("a", "missing", 0), SMALL, QUESTION));
        var second = incoming(turn("a", "second", 0), SMALL, QUESTION);
        var match = matcher.match(second);
        assertEquals(4, match.recordedSequence());
        assertEquals(DIFFERENT, match.comparison());
        var warning = match.warning().orElseThrow();
        assertEquals(MODEL_REQUEST_DRIFT, warning.code());
        assertEquals("second", warning.invocation().occurrenceKey());
        assertFalse(warning.toString().contains("private"));
        assertEquals(6, matcher.match(incoming(child("x", "a"), FIND, args)).recordedSequence());
        assertEquals(
                List.of(0L, 2L),
                matcher.unconsumed().stream().map(Diagnostic::recordedSequence).toList());
        assertEquals(
                0,
                matcher.match(incoming(turn("b", "first", 0), SMALL, QUESTION)).recordedSequence());
        assertEquals(2, matcher.match(incoming(child("y", "b"), FIND, args)).recordedSequence());
        rejects(REPLAY_DUPLICATE_CONSUMPTION, matcher, second);
        assertTrue(matcher.unconsumed().isEmpty());
    }

    @Test
    void retriesMustStayBoundAndInOrderBeforeToolMatching() {
        var first = turn("a", null, 0);
        var retry = turn("a", null, 1);
        var t = child("t", "a");
        var store =
                save(
                        List.of(
                                event(0, MODEL_REQUEST, first, SMALL, QUESTION),
                                event(1, MODEL_ERROR, first, SMALL, new Scalar("failure")),
                                event(2, MODEL_REQUEST, retry, SMALL, QUESTION),
                                event(3, MODEL_RESPONSE, retry, SMALL, QUESTION),
                                event(4, TOOL_CALL, t, FIND, QUESTION),
                                event(5, TOOL_RESULT, t, FIND, QUESTION)));
        var matcher = store.matcher("one");
        var next = incoming(turn("current", null, 1), SMALL, QUESTION);
        rejects(REPLAY_UNMATCHED_ATTEMPT, matcher, next);
        matcher.match(request(QUESTION));
        assertEquals(
                List.of(REPLAY_UNCONSUMED_ATTEMPT, REPLAY_UNCONSUMED_INTERACTION),
                matcher.unconsumed().stream().map(Diagnostic::code).toList());
        rejects(REPLAY_UNMATCHED_ATTEMPT, matcher, tool(QUESTION));
        rejects(
                REPLAY_UNMATCHED_INTERACTION,
                matcher,
                incoming(turn("other", null, 1), SMALL, QUESTION));
        assertEquals(2, matcher.match(next).recordedSequence());
        assertEquals(4, matcher.match(tool(QUESTION)).recordedSequence());
        rejects(
                REPLAY_UNMATCHED_ATTEMPT,
                matcher,
                incoming(turn("current", null, 2), SMALL, QUESTION));
    }

    @Test
    void positionsCannotBeSkippedOrUsedAcrossScenariosAndExecutions() {
        var first = new Invocation("a", null, "turn", null, 0, 0);
        var second = new Invocation("b", null, "turn", null, 1, 0);
        var store =
                save(
                        List.of(
                                event(0, MODEL_REQUEST, first, SMALL, QUESTION),
                                event(1, MODEL_RESPONSE, first, SMALL, QUESTION),
                                event(2, MODEL_REQUEST, second, SMALL, QUESTION),
                                event(3, MODEL_RESPONSE, second, SMALL, QUESTION)));
        var matcher = store.matcher("one");
        rejects(REPLAY_UNMATCHED_INTERACTION, matcher, incoming(second, SMALL, QUESTION));
        var wrong =
                new ExecutionEvent(
                        "another",
                        "live",
                        "example",
                        0,
                        first,
                        MODEL_REQUEST,
                        Provenance.LIVE,
                        SMALL,
                        Instant.EPOCH,
                        null,
                        null,
                        QUESTION);
        rejects(REPLAY_UNMATCHED_INTERACTION, matcher, wrong);
        assertEquals(0, matcher.match(incoming(first, SMALL, QUESTION)).recordedSequence());
        rejects(
                REPLAY_UNMATCHED_INTERACTION,
                matcher,
                event(4, MODEL_REQUEST, second, SMALL, QUESTION));
        assertEquals(2, matcher.match(incoming(second, SMALL, QUESTION)).recordedSequence());
    }

    @Test
    void incomingRedactionIsAppliedBeforeCompatibleHashesAndBeforeToolComparison() {
        var store = save(QUESTION, QUESTION);
        var read =
                new CapturePolicy(
                        Set.of(), KEYS, Map.of(), Set.of(), Map.of("current", "restricted"));
        var matcher = new RecordingStore(root, "demo", read).matcher("one");
        var warning = matcher.match(request(new Scalar("restricted"))).warning().orElseThrow();
        assertEquals(CAPTURED, warning.recordedAvailability());
        assertEquals(REDACTED, warning.incomingAvailability());
        assertEquals(MODEL_REQUEST_DRIFT_UNAVAILABLE, warning.code());
        var error = rejects(RECORDING_PAYLOAD_UNAVAILABLE, matcher, tool(new Scalar("restricted")));
        assertFalse(error.getMessage().contains("restricted"));
        assertEquals(1, matcher.unconsumed().size());
        assertEquals(EQUAL, matcher.match(tool(QUESTION)).comparison());
        assertFalse(store.load("one").requestFingerprints().isEmpty());
    }

    private static List<ExecutionEvent> modelPair(Model model) {
        var invocation = turn("m", null, 0);
        return List.of(
                event(0, MODEL_REQUEST, invocation, model, QUESTION),
                event(1, MODEL_RESPONSE, invocation, model, new Scalar("answer")));
    }

    @ParameterizedTest
    @EnumSource(DriftPolicy.class)
    void withheldModelMetadataOnEitherSideFollowsTheDriftPolicy(DriftPolicy drift) {
        var absent = new Model(null, null);
        var store = save(modelPair(absent));
        var policy =
                new CapturePolicy(
                        Set.of(), KEYS, Map.of(), Set.of(), Map.of("current", "internal-"));
        var read = new RecordingStore(root, "demo", policy);
        var current = turn("current", null, 0);
        var clean = incoming(current, absent, QUESTION);
        assertEquals(EQUAL, read.matcher("one").match(clean).comparison());
        var cases =
                Map.of(
                        "name", new Model(null, "internal-model"),
                        "provider", new Model("internal-provider", null),
                        "profile", new Model(null, null, "internal-profile"));
        cases.forEach(
                (id, restricted) -> {
                    var saved =
                            store.record(
                                    id, "recorded", SUCCEEDED, modelPair(restricted), EXTERNAL);
                    assertTrue(saved.requestFingerprints().containsKey(0L));
                    var filtered = read.load(id);
                    assertTrue(filtered.requestFingerprints().isEmpty());
                    for (var event : filtered.events())
                        assertFalse(EventJson.write(event).contains("internal-"));
                    checkUnavailable(read.matcher(id, drift, Normalization.NONE), clean, drift);
                    checkUnavailable(
                            read.matcher("one", drift, Normalization.NONE),
                            incoming(current, restricted, QUESTION),
                            drift);
                });
    }

    private static void checkUnavailable(
            RequestMatcher matcher, ExecutionEvent request, DriftPolicy drift) {
        if (drift == FAIL) {
            var error = rejects(MODEL_REQUEST_DRIFT_UNAVAILABLE, matcher, request);
            assertFalse(error.getMessage().contains("internal-"));
            assertEquals(1, matcher.unconsumed().size());
        } else {
            var match = matcher.match(request);
            assertEquals(drift == IGNORE ? SKIPPED : UNAVAILABLE, match.comparison());
            if (drift == WARN) {
                assertEquals(MODEL_REQUEST_DRIFT_UNAVAILABLE, match.warning().orElseThrow().code());
                assertFalse(match.warning().toString().contains("internal-"));
            } else assertTrue(match.warning().isEmpty());
            assertTrue(matcher.unconsumed().isEmpty());
        }
    }

    @Test
    void withheldLabelsStayUnavailableAfterPublicationAndLooserReads() throws Exception {
        var model = new Model("provider", "internal-model", "effective-v1");
        var policy =
                new CapturePolicy(
                        FULL.enabled(), KEYS, Map.of(), Set.of(), Map.of("deny", "internal-model"));
        var writer = new RecordingStore(root, "demo", policy);
        var saved = writer.record("one", "recorded", SUCCEEDED, modelPair(model), INLINE);
        assertTrue(saved.requestFingerprints().isEmpty());
        assertFalse(
                Files.readString(root.resolve("demo/recordings/one/events.jsonl"))
                        .contains("internal-model"));
        var reader = new RecordingStore(root, "demo", FULL);
        var first = reader.load("one").events().getFirst();
        assertEquals(QUESTION, first.payload());
        assertEquals(new Model("provider", null, "effective-v1", true), first.target());
        assertEquals(
                first.target(), policy.modelTarget("provider", "internal-model", "effective-v1"));
        var absent = new Model("provider", null, "effective-v1");
        checkUnavailable(
                reader.matcher("one"), incoming(turn("current", null, 0), absent, QUESTION), WARN);
    }

    @Test
    void ignoreStillRejectsRestrictedLogicalIdentity() {
        save(QUESTION, QUESTION);
        var policy =
                new CapturePolicy(Set.of(), KEYS, Map.of(), Set.of(), Map.of("deny", "forbidden"));
        var store = new RecordingStore(root, "demo", policy);
        var matcher = store.matcher("one", IGNORE, Normalization.NONE);
        var incoming = incoming(turn("current", "forbidden", 0), SMALL, QUESTION);
        var error = assertThrows(RecordingException.class, () -> matcher.match(incoming));
        assertEquals(RecordingException.Code.CAPTURE_POLICY_ERROR, error.code());
        assertFalse(error.getMessage().contains("forbidden"));
        assertEquals(SKIPPED, matcher.match(request(QUESTION)).comparison());
    }

    @Test
    void matchingIncludesProviderModelAndPayloadButIgnoresObservationMetadata() {
        var store = save(QUESTION, QUESTION);
        var match = store.matcher("one").match(request(QUESTION));
        assertEquals(EQUAL, match.comparison());
        assertTrue(match.warning().isEmpty());
        for (var target : List.of(new Model("provider", "large"), new Model("other", "small"))) {
            var changed = incoming(turn("current", null, 0), target, QUESTION);
            rejects(MODEL_REQUEST_DRIFT, store.matcher("one", FAIL, Normalization.NONE), changed);
        }
        var differentCoverage =
                incoming(
                        turn("current", null, 0),
                        new Model("provider", "small", "effective-v1"),
                        QUESTION);
        rejects(
                MODEL_REQUEST_DRIFT_UNAVAILABLE,
                store.matcher("one", FAIL, Normalization.NONE),
                differentCoverage);
    }

    @ParameterizedTest
    @EnumSource(DriftPolicy.class)
    void driftPolicyGovernsOnlyModelComparison(DriftPolicy drift) {
        var store = save(QUESTION, QUESTION);
        var matcher = store.matcher("one", drift, Normalization.NONE);
        var different = request(new Scalar("private new question"));
        if (drift == FAIL) {
            rejects(MODEL_REQUEST_DRIFT, matcher, different);
            assertEquals(EQUAL, matcher.match(request(QUESTION)).comparison());
        } else {
            var match = matcher.match(different);
            assertEquals(drift == IGNORE ? SKIPPED : DIFFERENT, match.comparison());
            assertEquals(drift == WARN, match.warning().isPresent());
        }
        rejects(
                REPLAY_TOOL_MISMATCH,
                matcher,
                incoming(child("tool", "current"), new Tool("other"), QUESTION));
        rejects(REPLAY_TOOL_MISMATCH, matcher, tool(new Scalar("private other")));
        rejects(RECORDING_PAYLOAD_UNAVAILABLE, matcher, tool(new Omitted("missing")));
        assertEquals(EQUAL, matcher.match(tool(QUESTION)).comparison());
    }

    @ParameterizedTest
    @EnumSource(DriftPolicy.class)
    void unavailableIsDistinctFromDriftOnEitherSide(DriftPolicy drift) {
        var store = save(new Redacted("mandatory-v1"), QUESTION);
        var matcher = store.matcher("one", drift, Normalization.NONE);
        if (drift == FAIL) {
            var error = rejects(MODEL_REQUEST_DRIFT_UNAVAILABLE, matcher, request(QUESTION));
            assertEquals(REDACTED, error.diagnostic().recordedAvailability());
            return;
        }
        var match = matcher.match(request(QUESTION));
        if (drift == IGNORE) {
            assertEquals(SKIPPED, match.comparison());
            assertTrue(match.warning().isEmpty());
        } else {
            assertEquals(UNAVAILABLE, match.comparison());
            assertEquals(MODEL_REQUEST_DRIFT_UNAVAILABLE, match.warning().orElseThrow().code());
        }
    }

    @Test
    void currentPrivacyDisablesCachedEvidenceEvenWhenNormalizationWouldHideTheGap() {
        var data = EventJson.parseValue("{\"stamp\":\"private value\",\"id\":1}");
        var store = save(data, data);
        var hash = store.load("one").requestFingerprints().get(0L);
        assertNotNull(hash);
        var current = new CapturePolicy(Set.of(), KEYS, Map.of(), Set.of("stamp"), Map.of());
        var strict = new RecordingStore(root, "demo", current);
        assertTrue(strict.load("one").requestFingerprints().isEmpty());
        var rules = new Normalization(Set.of("/stamp"), Map.of("find", Set.of("/stamp")));
        var matcher = strict.matcher("one", WARN, rules);
        var warning = matcher.match(request(data)).warning().orElseThrow();
        assertEquals(MODEL_REQUEST_DRIFT_UNAVAILABLE, warning.code());
        assertEquals(PARTIAL, warning.recordedAvailability());
        assertEquals(PARTIAL, warning.incomingAvailability());
        assertFalse(warning.toString().contains(hash));
        assertFalse(warning.toString().contains("private"));
        rejects(RECORDING_PAYLOAD_UNAVAILABLE, matcher, tool(data));
        var original = store.matcher("one", FAIL, rules);
        rejects(MODEL_REQUEST_DRIFT_UNAVAILABLE, original, request(new Omitted("missing")));
        original.match(request(data));
        var partial =
                new ObjectValue(
                        Map.of("id", new Scalar(1), "stamp", new Redacted("mandatory-v1")),
                        Set.of());
        rejects(RECORDING_PAYLOAD_UNAVAILABLE, original, tool(partial));
    }

    @Test
    void canonicalizationPreservesArrayOrderAndOnlyExplicitPathsIgnoreValues() {
        var data = EventJson.parseValue("{\"items\":[{\"stamp\":\"old\"},2],\"amount\":1.00}");
        var equal = EventJson.parseValue("{\"amount\":1e0,\"items\":[{\"stamp\":\"old\"},2.0]}");
        var changed = EventJson.parseValue("{\"amount\":1,\"items\":[{\"stamp\":\"new\"},2]}");
        var reordered = EventJson.parseValue("{\"amount\":1,\"items\":[2,{\"stamp\":\"old\"}]}");
        var store = save(data, data);
        var exact = store.matcher("one");
        assertEquals(EQUAL, exact.match(request(equal)).comparison());
        rejects(REPLAY_TOOL_MISMATCH, exact, tool(changed));
        assertEquals(EQUAL, exact.match(tool(equal)).comparison());
        assertEquals(DIFFERENT, store.matcher("one").match(request(changed)).comparison());
        var paths = Set.of("/items/0/stamp");
        var matcher = store.matcher("one", FAIL, new Normalization(paths, Map.of("find", paths)));
        rejects(MODEL_REQUEST_DRIFT, matcher, request(reordered));
        assertEquals(EQUAL, matcher.match(request(changed)).comparison());
        rejects(REPLAY_TOOL_MISMATCH, matcher, tool(reordered));
        assertEquals(EQUAL, matcher.match(tool(changed)).comparison());
        var other = store.matcher("one", WARN, new Normalization(paths, Map.of("other", paths)));
        other.match(request(changed));
        rejects(REPLAY_TOOL_MISMATCH, other, tool(changed));
        assertEquals(data, store.load("one").events().getFirst().payload());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "missing",
                "canonicalisationVersion",
                "normalisationProfile",
                "normalisationVersion"
            })
    void staleOrMissingMatchingMetadataRecomputesFromThePermittedInputs(String field)
            throws Exception {
        var store = save(QUESTION, QUESTION);
        var path = root.resolve("demo/recordings/one/manifest.json");
        var manifest = (ObjectNode) new ObjectMapper().readTree(Files.readString(path));
        var matching = (ObjectNode) manifest.get("matching");
        assertEquals("model-request-v2", matching.get("canonicalisationVersion").asText());
        switch (field) {
            case "missing" -> manifest.remove("matching");
            case "canonicalisationVersion" -> {
                manifest.put("schemaVersion", "1.0.0");
                matching.put(field, "payload-v1");
            }
            default -> matching.put(field, "previous");
        }
        ((ObjectNode) manifest.at("/requestFingerprints/0")).put("sha256", "0".repeat(64));
        Files.writeString(path, manifest.toString());
        assertTrue(store.load("one").requestFingerprints().isEmpty());
        assertEquals(EQUAL, store.matcher("one").match(request(QUESTION)).comparison());
        assertEquals(
                DIFFERENT, store.matcher("one").match(request(new Scalar("new"))).comparison());
        var effective =
                incoming(
                        turn("current", null, 0),
                        new Model("provider", "small", "effective-v1"),
                        QUESTION);
        assertEquals(UNAVAILABLE, store.matcher("one").match(effective).comparison());
    }
}
