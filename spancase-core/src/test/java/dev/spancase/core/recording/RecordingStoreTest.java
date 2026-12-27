package dev.spancase.core.recording;

import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.event.ExecutionEvent.Outcome.*;
import static dev.spancase.core.event.Payload.Availability.*;
import static dev.spancase.core.recording.CapturePolicy.Category;
import static dev.spancase.core.recording.RecordingException.Code.*;
import static dev.spancase.core.recording.RecordingStore.Storage.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.spancase.core.event.EventJson;
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.Invocation;
import dev.spancase.core.event.Payload;
import dev.spancase.core.event.Payload.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

class RecordingStoreTest {
    static List<Map<String, Payload>> unusableRoles() {
        return List.of(
                Map.of(),
                Map.of("role", new Redacted("contact")),
                Map.of("role", new Omitted("metadata")),
                Map.of("role", new Scalar(null)),
                Map.of("role", new Scalar(false)),
                Map.of("role", new Scalar("unknown")),
                Map.of("role", new Scalar("u!ser")));
    }

    @ParameterizedTest
    @MethodSource("unusableRoles")
    void unavailableMessageRoleWithholdsContentBeforeFingerprintingOrStorage(
            Map<String, Payload> role) throws Exception {
        var message = new HashMap<>(role);
        message.put("content", new Scalar("SYNTHETIC-RESULT"));
        var saved = recordMessage(message);
        assertEquals(PARTIAL, saved.events().getFirst().payload().availability());
        assertTrue(saved.requestFingerprints().isEmpty());
        assertTrue(seal().get("requestFingerprints").isEmpty());
        assertFalse(Files.exists(bundle().resolve("payloads")));
        assertFalse(Files.readString(stream()).contains("SYNTHETIC-RESULT"));
        assertFalse(Files.readString(manifest()).contains("SYNTHETIC-RESULT"));
    }

    @Test
    void knownUserMessageRemainsAvailableForComparison() throws Exception {
        var saved =
                recordMessage(
                        Map.of("role", new Scalar("user"), "content", new Scalar("question")));
        assertEquals(CAPTURED, saved.events().getFirst().payload().availability());
        assertEquals(Set.of(0L), saved.requestFingerprints().keySet());
        assertTrue(Files.readString(bundle().resolve("payloads/1.json")).contains("question"));
    }

    @ParameterizedTest
    @EnumSource(RecordingStore.Storage.class)
    void scalarHistoryEntryIsWithheldBeforeStorageAndFingerprinting(RecordingStore.Storage storage)
            throws Exception {
        var policy =
                new CapturePolicy(
                        Set.of(Category.MODEL_REQUEST),
                        Set.of("messages", "role", "content"),
                        Map.of(),
                        Set.of(),
                        Map.of());
        var user =
                new ObjectValue(
                        Map.of("role", new Scalar("user"), "content", new Scalar("question")),
                        Set.of());
        var messages =
                new ArrayValue(List.of(user, new Scalar("SYNTHETIC-RESULT"), new Scalar(null)));
        var request = new ObjectValue(Map.of("messages", messages), Set.of());
        var saved =
                new RecordingStore(root, "demo", policy)
                        .record(
                                "one",
                                "run",
                                SUCCEEDED,
                                List.of(
                                        event("run", 0, MODEL_REQUEST, request),
                                        pair("run").getLast()),
                                storage);

        var retained = (ObjectValue) saved.events().getFirst().payload();
        var items = ((ArrayValue) retained.fields().get("messages")).items();
        assertEquals(user, items.get(0));
        assertEquals(REDACTED, items.get(1).availability());
        assertEquals(new Scalar(null), items.get(2));
        assertEquals(PARTIAL, retained.availability());
        assertTrue(saved.requestFingerprints().isEmpty());
        assertTrue(seal().get("requestFingerprints").isEmpty());
        assertFalse(Files.exists(bundle().resolve("payloads")));
        assertFalse(Files.readString(stream()).contains("SYNTHETIC-RESULT"));
        assertFalse(Files.readString(manifest()).contains("SYNTHETIC-RESULT"));
    }

    @Test
    void scalarHistoryRequiresExplicitClassificationEvenOnRead() {
        var keys = Set.of("chatHistory", "text");
        var classified =
                new CapturePolicy(
                        Set.of(Category.MODEL_REQUEST, Category.TOOL_RESULT),
                        keys,
                        Map.of("chatHistory", Category.TOOL_RESULT),
                        Set.of(),
                        Map.of());
        var history = new ArrayValue(List.of(new Scalar("permitted result")));
        var request =
                new ObjectValue(
                        Map.of("chatHistory", history, "text", new Scalar("ordinary text")),
                        Set.of());
        var saved =
                new RecordingStore(root, "demo", classified)
                        .record(
                                "one",
                                "run",
                                SUCCEEDED,
                                List.of(
                                        event("run", 0, MODEL_REQUEST, request),
                                        pair("run").getLast()),
                                EXTERNAL);
        assertEquals(request, saved.events().getFirst().payload());
        assertEquals(Set.of(0L), saved.requestFingerprints().keySet());

        var unclassified = new CapturePolicy(Set.of(), keys, Map.of(), Set.of(), Map.of());
        var loaded = new RecordingStore(root, "demo", unclassified).load("one");
        var fields = ((ObjectValue) loaded.events().getFirst().payload()).fields();
        assertEquals(new Scalar("ordinary text"), fields.get("text"));
        assertEquals(
                REDACTED,
                ((ArrayValue) fields.get("chatHistory")).items().getFirst().availability());
        assertTrue(loaded.requestFingerprints().isEmpty());
    }

    @Test
    void removingTheRoleOnReadWithholdsTheWholeMessageAndInvalidatesDriftEvidence() {
        var saved =
                recordMessage(
                        Map.of("role", new Scalar("user"), "content", new Scalar("question")));
        assertFalse(saved.requestFingerprints().isEmpty());
        var stricter =
                new CapturePolicy(
                        Set.of(),
                        Set.of("messages", "role", "content"),
                        Map.of(),
                        Set.of("messages.role"),
                        Map.of());
        var loaded = new RecordingStore(root, "demo", stricter).load("one");
        var request = (ObjectValue) loaded.events().getFirst().payload();
        var messages = (ArrayValue) request.fields().get("messages");
        assertEquals(REDACTED, messages.items().getFirst().availability());
        assertTrue(loaded.requestFingerprints().isEmpty());
    }

    private Recording recordMessage(Map<String, Payload> fields) {
        var policy =
                new CapturePolicy(
                        Set.of(Category.MODEL_REQUEST),
                        Set.of("messages", "role", "content"),
                        Map.of(),
                        Set.of(),
                        Map.of());
        var messages = new ArrayValue(List.of(new ObjectValue(fields, Set.of())));
        var request = new ObjectValue(Map.of("messages", messages), Set.of());
        return new RecordingStore(root, "demo", policy)
                .record(
                        "one",
                        "run",
                        SUCCEEDED,
                        List.of(event("run", 0, MODEL_REQUEST, request), pair("run").getLast()),
                        EXTERNAL);
    }

    @Test
    void promotionRejectsANonzeroFirstPositionEvenWithAnUpdatedDigest() throws Exception {
        var store = store(root);
        store.record("one", "run", SUCCEEDED, pair("run"), INLINE);
        var modified =
                Files.readString(stream()).replace("\"attempt\":0", "\"attempt\":0,\"position\":1");
        reseal(seal(), modified.getBytes(UTF_8));
        assertEquals(
                1,
                fails(RECORDING_INVALID, () -> store.forPromotion("one", Set.of())).eventNumber());
    }

    @Test
    void promotionRechecksParentOutcomeEvenWhenStreamIntegrityIsValid() throws Exception {
        var events = new ArrayList<>(pair("run"));
        events.add(event("run", 2, TOOL_CALL, new Scalar("args")));
        events.add(event("run", 3, TOOL_RESULT, new Scalar("result")));
        var store = store(root);
        store.record("one", "run", SUCCEEDED, events, INLINE);
        var lines = Files.readAllLines(stream());
        lines.set(
                1,
                lines.get(1)
                        .replace("MODEL_RESPONSE", "MODEL_ERROR")
                        .replace("SUCCEEDED", "FAILED"));
        reseal(seal(), (String.join("\n", lines) + "\n").getBytes(UTF_8));
        assertEquals(
                3,
                fails(RECORDING_INVALID, () -> store.forPromotion("one", Set.of())).eventNumber());
    }

    @Test
    void newerMinorMayExtendReferencesButCannotSupplyCompetingPayloadForms() throws Exception {
        var store = store(root);
        var original = store.record("one", "run", SUCCEEDED, pair("run"), EXTERNAL);
        var data = seal().put("schemaVersion", "1.2.0");
        String stream = Files.readString(stream());
        String extended =
                stream.replace("\"reference\":", "\"displayHint\":\"plain-text\",\"reference\":");
        reseal(data, extended.getBytes(UTF_8));
        assertEquals(original, store.load("one"));
        for (String name :
                List.of(
                        "value",
                        "fields",
                        "items",
                        "omitted",
                        "redacted",
                        "availability",
                        "withheld")) {
            String conflict =
                    stream.replace("\"reference\":", "\"" + name + "\":null,\"reference\":");
            reseal(data, conflict.getBytes(UTF_8));
            assertEquals(1, fails(RECORDING_INVALID, () -> store.load("one")).eventNumber());
        }
    }

    @Test
    void payloadDiagnosticsReportSafeLocationAndReason() {
        var store = new RecordingStore(root, "demo");
        var candidate = store.record("one", "run", SUCCEEDED, pair("run"), INLINE);
        var failure =
                fails(
                        RECORDING_PAYLOAD_UNAVAILABLE,
                        () -> candidate.requirePayloads(Set.of(MODEL_REQUEST)));
        assertEquals("demo", failure.scenarioId());
        assertEquals("one", failure.recordingId());
        assertEquals(1, failure.eventNumber());
        assertEquals(MODEL_REQUEST, failure.kind().orElseThrow());
        assertEquals(OMITTED, failure.availability().orElseThrow());
        assertFalse(failure.getMessage().contains("country"));
    }

    @Test
    void messageHistoryAndOpaqueCopiesCannotBypassCategorySelection() throws Exception {
        var policy =
                new CapturePolicy(
                        Set.of(Category.MODEL_REQUEST),
                        Set.of("messages", "content", "role"),
                        Map.of(),
                        Set.of(),
                        Map.of());
        var messages =
                new ArrayValue(
                        List.of(
                                new ObjectValue(
                                        Map.of(
                                                "role",
                                                new Scalar("assistant"),
                                                "content",
                                                new Scalar("withheld-output")),
                                        Set.of()),
                                new ObjectValue(
                                        Map.of(
                                                "role",
                                                new Scalar("tool"),
                                                "content",
                                                new Scalar("withheld-result")),
                                        Set.of()),
                                new Scalar("{\"email\":\"withheld-email\"}"),
                                new Scalar(null)));
        var request = new ObjectValue(Map.of("messages", messages), Set.of());
        var store = new RecordingStore(root, "demo", policy);
        var saved =
                store.record(
                        "one",
                        "run",
                        SUCCEEDED,
                        List.of(
                                event("run", 0, MODEL_REQUEST, request),
                                event("run", 1, MODEL_RESPONSE, new Scalar("withheld-output"))),
                        INLINE);
        var retained = (ObjectValue) saved.events().getFirst().payload();
        var array = (ArrayValue) retained.fields().get("messages");
        assertEquals(
                List.of(OMITTED, OMITTED, REDACTED, CAPTURED),
                array.items().stream().map(Payload::availability).toList());
        assertTrue(saved.requestFingerprints().isEmpty());
        assertFalse(Files.readString(stream()).contains("withheld-"));
    }

    @Test
    void partialToolArgumentsAndFailedRetryEvidenceBlockPromotionWhenRequired() {
        var store = store(root);
        var tool =
                event(
                        "run",
                        2,
                        TOOL_CALL,
                        new ObjectValue(Map.of("unknown", new Scalar("private")), Set.of()));
        var failed = event("run", 3, TOOL_ERROR, new Redacted("hidden"));
        var retry = new Invocation("t", "m", "find", null, null, 1);
        var toolRetry =
                new ExecutionEvent(
                        "demo",
                        "run",
                        "e4",
                        4,
                        retry,
                        TOOL_CALL,
                        tool.provenance(),
                        tool.target(),
                        Instant.EPOCH,
                        null,
                        null,
                        new Scalar("args"));
        var result =
                new ExecutionEvent(
                        "demo",
                        "run",
                        "e5",
                        5,
                        retry,
                        TOOL_RESULT,
                        tool.provenance(),
                        tool.target(),
                        Instant.EPOCH,
                        null,
                        null,
                        new Scalar("done"));
        var events = new ArrayList<>(pair("run"));
        events.addAll(List.of(tool, failed, toolRetry, result));
        store.record("one", "run", SUCCEEDED, events, EXTERNAL);
        assertEquals(
                3,
                fails(
                                RECORDING_PAYLOAD_UNAVAILABLE,
                                () -> store.forPromotion("one", Set.of(TOOL_CALL)))
                        .eventNumber());
        assertEquals(
                4,
                fails(
                                RECORDING_PAYLOAD_UNAVAILABLE,
                                () -> store.forPromotion("one", Set.of(TOOL_ERROR)))
                        .eventNumber());
        assertEquals(6, store.forPromotion("one", Set.of(TOOL_RESULT)).events().size());
    }

    @Test
    void missingSealAndMissingCountCannotBecomeAnEmptyCandidate() throws Exception {
        var store = store(root);
        store.record("one", "run", SUCCEEDED, List.of(), INLINE);
        var data = seal();
        data.remove("eventCount");
        Files.writeString(manifest(), data.toString());
        fails(RECORDING_INVALID, () -> store.forPromotion("one", Set.of()));
        Files.delete(manifest());
        fails(RECORDING_INCOMPLETE, () -> store.forPromotion("one", Set.of()));
    }

    @Test
    void unsupportedEmbeddedFingerprintOrConflictingReferenceIsRejected() throws Exception {
        var store = store(root);
        store.record("one", "run", SUCCEEDED, pair("run"), EXTERNAL);
        var data = seal();
        var invalid = data.deepCopy();
        ((ObjectNode) invalid.at("/requestFingerprints/0")).put("sha256", "0".repeat(64));
        Files.writeString(manifest(), invalid.toString());
        assertEquals(1, fails(RECORDING_INVALID, () -> store.load("one")).eventNumber());
        String altered = Files.readString(stream()).replace("payloads/1.json", "payloads/2.txt");
        reseal(data, altered.getBytes(UTF_8));
        assertEquals(1, fails(RECORDING_INVALID, () -> store.load("one")).eventNumber());
    }

    @TempDir Path root;
    static final Clock CLOCK = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
    static final ObjectMapper JSON = new ObjectMapper();
    static final CapturePolicy ALL =
            new CapturePolicy(
                    EnumSet.allOf(Category.class),
                    Set.of("country", "contact", "value"),
                    Map.of(),
                    Set.of(),
                    Map.of());

    static ExecutionEvent event(String run, int index, ExecutionEvent.Kind kind, Payload payload) {
        boolean tool = kind.name().startsWith("TOOL");
        return new ExecutionEvent(
                "demo",
                run,
                "e" + index,
                index,
                tool
                        ? new Invocation("t", "m", "find", null, null, 0)
                        : new Invocation("m", null, "turn", null, null, 0),
                kind,
                ExecutionEvent.Provenance.LIVE,
                tool ? new ExecutionEvent.Tool("find") : new ExecutionEvent.Model("test", "small"),
                Instant.EPOCH,
                null,
                null,
                payload);
    }

    static List<ExecutionEvent> pair(String run) {
        return List.of(
                event(
                        run,
                        0,
                        MODEL_REQUEST,
                        new ObjectValue(Map.of("country", new Scalar("ZA")), Set.of())),
                event(run, 1, MODEL_RESPONSE, new Scalar(run + "\r\nline\né")));
    }

    static RecordingStore store(Path root) {
        return new RecordingStore(root, "demo", ALL, CLOCK);
    }

    Path bundle() {
        return root.resolve("demo/recordings/one");
    }

    Path manifest() {
        return bundle().resolve("manifest.json");
    }

    Path stream() {
        return bundle().resolve("events.jsonl");
    }

    ObjectNode seal() throws Exception {
        return (ObjectNode) JSON.readTree(Files.readString(manifest()));
    }

    static RecordingException fails(RecordingException.Code code, Executable action) {
        var error = assertThrows(RecordingException.class, action);
        assertEquals(code, error.code());
        assertNull(error.getCause());
        return error;
    }

    @Test
    void recordingSeparatesProducerVersionFromSchemaVersion() throws Exception {
        store(root).record("one", "run", SUCCEEDED, pair("run"), INLINE);
        var metadata = seal();
        assertEquals("spancase-core", metadata.path("producer").asText());
        try (var version = Bundle.class.getResourceAsStream("producer-version.txt")) {
            assertNotNull(version);
            assertEquals(
                    new String(version.readAllBytes(), UTF_8).strip(),
                    metadata.path("producerVersion").asText());
        }
        assertEquals(EventJson.CURRENT_VERSION, metadata.path("schemaVersion").asText());
    }

    @Test
    void metadataOnlyIsTheDefaultAndPromotionRevalidatesTheSeal() throws Exception {
        var store = new RecordingStore(root, "demo");
        var recording = store.record("one", "run", SUCCEEDED, pair("run"), INLINE);
        assertEquals(recording, store.load("one"));
        assertTrue(
                recording.events().stream().allMatch(e -> e.payload().availability() == OMITTED));
        assertFalse(Files.readString(stream()).contains("country"));
        assertFalse(seal().has("matching"));
        assertFalse(Files.exists(root.resolve("demo/baseline.json")));
        assertEquals(
                2,
                fails(
                                RECORDING_PAYLOAD_UNAVAILABLE,
                                () -> store.forPromotion("one", Set.of(MODEL_RESPONSE)))
                        .eventNumber());
        var json = seal().put("captureState", "INCOMPLETE");
        Files.writeString(manifest(), json.toString());
        fails(RECORDING_INCOMPLETE, () -> store.forPromotion("one", Set.of()));
    }

    @Test
    void externalPayloadsAreVerifiedAndHydratedAndFingerprintsRequireCompatibility()
            throws Exception {
        var store = store(root);
        var original = store.record("one", "run", SUCCEEDED, pair("run"), EXTERNAL);
        assertEquals(pair("run"), original.events());
        assertEquals(original, store.load("one"));
        assertEquals(Set.of(0L), original.requestFingerprints().keySet());
        assertArrayEquals(
                "run\r\nline\né".getBytes(UTF_8),
                Files.readAllBytes(bundle().resolve("payloads/2.txt")));
        assertTrue(Files.readString(stream()).contains("payloads/1.json"));
        var seal = seal();
        assertEquals("identity", seal.at("/matching/normalisationProfile").asText());
        assertTrue(seal.at("/matching/normalisationVersion").isTextual());
        assertTrue(seal.at("/matching/canonicalisationVersion").isTextual());
        seal.remove("matching");
        Files.writeString(manifest(), seal.toString());
        assertTrue(store.load("one").requestFingerprints().isEmpty());
        Path payload = bundle().resolve("payloads/2.txt");
        Files.writeString(payload, "changed");
        assertEquals(2, fails(RECORDING_INVALID, () -> store.load("one")).eventNumber());
        Files.delete(payload);
        assertEquals(
                2,
                fails(RECORDING_PAYLOAD_UNAVAILABLE, () -> store.forPromotion("one", Set.of()))
                        .eventNumber());
    }

    @Test
    void strictFramingAndEncodingAreCheckedEvenWithAnUpdatedDigest() throws Exception {
        var store = store(root);
        store.record("one", "run", SUCCEEDED, pair("run"), INLINE);
        String original = Files.readString(stream());
        assertTrue(original.endsWith("\n"));
        assertEquals(2, original.lines().count());
        assertFalse(original.contains("\r"));
        var seal = seal();
        String digest = seal.get("eventsSha256").asText();
        assertEquals(sha(original.getBytes(UTF_8)), digest);
        Files.writeString(stream(), original.replace("ZA", "GB"));
        fails(RECORDING_INVALID, () -> store.load("one"));
        for (var bad :
                List.of(
                        "\uFEFF" + original,
                        original.replace("\n", "\r\n"),
                        original.stripTrailing(),
                        original + "\n",
                        original.replace("ZA", "Z\rA"))) {
            byte[] bytes = bad.getBytes(UTF_8);
            reseal(seal, bytes);
            fails(RECORDING_INVALID, () -> store.load("one"));
        }
        byte[] bad = original.getBytes(UTF_8);
        bad[original.indexOf("ZA")] = (byte) 0xff;
        reseal(seal, bad);
        fails(RECORDING_INVALID, () -> store.load("one"));
    }

    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private void reseal(ObjectNode seal, byte[] bytes) throws Exception {
        Files.write(stream(), bytes);
        Files.writeString(manifest(), seal.put("eventsSha256", sha(bytes)).toString());
    }

    @Test
    void manifestIntegrityCompatibilityAndPathConfinement() throws Exception {
        var store = store(root);
        store.record("one", "run", SUCCEEDED, pair("run"), EXTERNAL);
        var original = seal();
        for (var bad :
                List.of(
                        original.deepCopy().put("eventCount", 3),
                        original.deepCopy().put("eventCount", "2"),
                        original.deepCopy().put("eventsPath", "../events.jsonl"),
                        original.deepCopy().put("scenarioId", "elsewhere"),
                        original.deepCopy().put("executionId", "another"))) {
            Files.writeString(manifest(), bad.toString());
            fails(RECORDING_INVALID, () -> store.load("one"));
        }
        var unsafe = original.deepCopy();
        ((ObjectNode) unsafe.at("/payloads/0")).put("path", "payloads/../../outside");
        Files.writeString(manifest(), unsafe.toString());
        fails(RECORDING_INVALID, () -> store.load("one"));
        for (String id : List.of("..", "a/b", "a\\b", ".stage-1", "c:escape", "nul", "con.txt"))
            fails(RECORDING_INVALID, () -> store.load(id));
        Files.writeString(manifest(), original.deepCopy().put("schemaVersion", "2.0.0").toString());
        fails(RECORDING_SCHEMA_UNSUPPORTED, () -> store.load("one"));
        original.putArray("requiredFeatures").add("future");
        Files.writeString(manifest(), original.toString());
        fails(RECORDING_SCHEMA_UNSUPPORTED, () -> store.load("one"));
    }

    @Test
    void emptyStreamAndFailedExecutionCanBeValid() throws Exception {
        var store = store(root);
        store.record("one", "run", FAILED, List.of(), INLINE);
        assertEquals(0, Files.size(stream()));
        assertEquals(sha(new byte[0]), seal().get("eventsSha256").asText());
        assertEquals(FAILED, store.forPromotion("one", Set.of()).outcome());
        var events =
                List.of(
                        event("run", 0, MODEL_REQUEST, new Scalar(null)),
                        event("run", 1, MODEL_ERROR, new Scalar("failure")));
        assertEquals(events, store.record("run", FAILED, events).events());
    }

    @Test
    void invalidRelationshipsAndIncompleteAttemptsNeverPublish() {
        var store = store(root);
        var events = pair("run");
        fails(
                RECORDING_INCOMPLETE,
                () -> store.record("one", "run", SUCCEEDED, events.subList(0, 1), INLINE));
        for (var invalid :
                List.of(
                        List.of(events.getLast()),
                        List.of(events.getFirst(), events.getFirst()),
                        List.of(event("run", 0, TOOL_CALL, new Scalar("args"))),
                        pair("other"))) {
            fails(RECORDING_INVALID, () -> store.record("one", "run", SUCCEEDED, invalid, INLINE));
        }
        assertFalse(Files.exists(bundle()));
    }

    @Test
    void policyFiltersKeysSecretsAndEmbeddedCopiesBeforePersistence() throws Exception {
        var policy =
                new CapturePolicy(
                        Set.of(Category.MODEL_REQUEST, Category.MODEL_RESPONSE),
                        Set.of(
                                "auth",
                                "apiKey",
                                "country",
                                "email",
                                "text",
                                "history",
                                "role",
                                "content",
                                "arguments",
                                "answer",
                                "nested",
                                "password",
                                "key"),
                        Map.of("answer", Category.TOOL_RESULT),
                        Set.of("email"),
                        Map.of("private-data", "sensitive"));
        var nested =
                new ObjectValue(
                        Map.of(
                                "country",
                                new Scalar("ZA"),
                                "email",
                                new Scalar("x@example.org"),
                                "text",
                                new Scalar("sensitive"),
                                "auth",
                                new Scalar("Bearer TOPSECRET"),
                                "apiKey",
                                new Scalar("TOPSECRET"),
                                "customer@example.org",
                                new Scalar("TOPSECRET"),
                                "password",
                                new Scalar("TOPSECRET"),
                                "key",
                                new Scalar("-----BEGIN PRIVATE KEY-----\nTOPSECRET")),
                        Set.of());
        var input =
                new ObjectValue(
                        Map.of(
                                "nested",
                                nested,
                                "answer",
                                new Scalar("TOPSECRET"),
                                "history",
                                new ArrayValue(
                                        List.of(
                                                new ObjectValue(
                                                        Map.of(
                                                                "role",
                                                                new Scalar("tool"),
                                                                "content",
                                                                new Scalar("TOPSECRET")),
                                                        Set.of()),
                                                new Scalar(null))),
                                "arguments",
                                new Scalar("TOPSECRET")),
                        Set.of());
        var events =
                List.of(
                        event("run", 0, MODEL_REQUEST, input),
                        event("run", 1, MODEL_RESPONSE, input));
        var saved =
                new RecordingStore(root, "demo", policy)
                        .record("one", "run", SUCCEEDED, events, EXTERNAL);
        assertTrue(saved.requestFingerprints().isEmpty());
        assertFalse(Files.exists(bundle().resolve("payloads")));
        for (String secret :
                List.of(
                        "TOPSECRET",
                        "@example.org",
                        "sensitive",
                        "apiKey",
                        "password",
                        "PRIVATE KEY"))
            assertFalse(
                    (Files.readString(stream()) + Files.readString(manifest())).contains(secret));
        for (var event : saved.events()) {
            var fields = ((ObjectValue) event.payload()).fields();
            assertEquals(PARTIAL, event.payload().availability());
            assertEquals(OMITTED, fields.get("arguments").availability());
            assertEquals(
                    new Scalar("ZA"), ((ObjectValue) fields.get("nested")).fields().get("country"));
            assertEquals(new Scalar(null), ((ArrayValue) fields.get("history")).items().get(1));
        }
        assertEquals(CAPTURED, input.availability());
    }

    @Test
    void stricterReadPolicyWithholdsEvidenceAndFingerprintsWithoutRewriting() throws Exception {
        store(root).record("one", "run", SUCCEEDED, pair("run"), EXTERNAL);
        var before = Files.readString(manifest());
        var stricter =
                new CapturePolicy(
                        Set.of(), Set.of("country"), Map.of(), Set.of("country"), Map.of());
        var read = new RecordingStore(root, "demo", stricter).load("one");
        assertEquals(PARTIAL, read.events().getFirst().payload().availability());
        assertEquals(CAPTURED, read.events().getLast().payload().availability());
        assertTrue(read.requestFingerprints().isEmpty());
        assertEquals(before, Files.readString(manifest()));
    }

    @Test
    void invalidRulesAndUnsafeMetadataFailWithoutStagingOrLeaking() {
        var config =
                fails(
                        CAPTURE_POLICY_ERROR,
                        () ->
                                new CapturePolicy(
                                        Set.of(),
                                        Set.of(),
                                        Map.of(),
                                        Set.of(),
                                        Map.of("bad", "[private")));
        assertFalse(config.toString().contains("private"));
        var failure =
                fails(
                        CAPTURE_POLICY_ERROR,
                        () ->
                                store(root)
                                        .record(
                                                "one",
                                                "customer@example.org",
                                                SUCCEEDED,
                                                List.of(),
                                                INLINE));
        assertFalse(failure.toString().contains("customer"));
        assertFalse(Files.exists(root.resolve("demo")));
    }

    @Test
    void deterministicBundleAtFixedTimeAndSafeCodecLimits() throws Exception {
        store(root).record("one", "run", SUCCEEDED, pair("run"), EXTERNAL);
        var other = root.resolve("other");
        store(other).record("one", "run", SUCCEEDED, pair("run"), EXTERNAL);
        for (String name :
                List.of("events.jsonl", "manifest.json", "payloads/1.json", "payloads/2.txt"))
            assertEquals(
                    -1,
                    Files.mismatch(
                            bundle().resolve(name),
                            other.resolve("demo/recordings/one").resolve(name)));
        var huge = event("run", 0, MODEL_REQUEST, new Scalar("x".repeat(1_000_001)));
        assertEquals(
                1,
                fails(
                                RECORDING_LIMIT_EXCEEDED,
                                () ->
                                        store(root)
                                                .record(
                                                        "big",
                                                        "run",
                                                        SUCCEEDED,
                                                        List.of(huge, pair("run").getLast()),
                                                        EXTERNAL))
                        .eventNumber());
        assertFalse(Files.exists(bundle().resolveSibling("big")));
    }
}
