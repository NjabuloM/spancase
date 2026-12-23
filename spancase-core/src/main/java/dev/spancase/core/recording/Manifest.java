package dev.spancase.core.recording;

import static dev.spancase.core.recording.RecordingException.Code.*;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;
import dev.spancase.core.event.EventJson;
import dev.spancase.core.event.ExecutionEvent.Outcome;
import dev.spancase.core.recording.RecordingException.Context;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;

/** Manifest data is internal. Only verified, policy-filtered information leaves the store. */
@JsonInclude(JsonInclude.Include.NON_NULL)
record Manifest(
        String format,
        String schemaVersion,
        String scenarioId,
        String recordingId,
        String executionId,
        String producer,
        String producerVersion,
        String createdAt,
        String captureState,
        Outcome outcome,
        String eventsPath,
        int eventCount,
        String eventsSha256,
        List<String> requiredFeatures,
        String policyVersion,
        List<CapturePolicy.Category> enabledCategories,
        List<String> ruleIds,
        List<Reference> payloads,
        List<Fingerprint> requestFingerprints,
        Matching matching) {

    record Reference(int event, String path, String sha256) {}

    record Fingerprint(int event, String sha256) {}

    record Matching(
            String canonicalisationVersion,
            String normalisationProfile,
            String normalisationVersion) {}

    static final Matching IDENTITY = new Matching("model-request-v2", "identity", "1");
    static final String STREAM = "events.jsonl";

    private static final JsonMapper JSON =
            JsonMapper.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .enable(
                            DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                            DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                            DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                    .disable(
                            DeserializationFeature.ACCEPT_FLOAT_AS_INT,
                            DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
                    .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
                    .withCoercionConfig(
                            LogicalType.Textual,
                            config -> {
                                for (var type :
                                        List.of(
                                                CoercionInputShape.Boolean,
                                                CoercionInputShape.Integer,
                                                CoercionInputShape.Float))
                                    config.setCoercion(type, CoercionAction.Fail);
                            })
                    .build();

    byte[] encode() throws IOException {
        return JSON.writerWithDefaultPrettyPrinter()
                .writeValueAsString(this)
                .replace("\r\n", "\n")
                .concat("\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    static Manifest decode(String json, Context context) {
        try {
            Manifest m = JSON.readValue(json, Manifest.class);
            if (m.requiredFeatures == null
                    || new HashSet<>(m.requiredFeatures).size() != m.requiredFeatures.size())
                throw context.error(RECORDING_INVALID);
            EventJson.checkCompatibility(m.schemaVersion, Set.copyOf(m.requiredFeatures));
            if (!"spancase".equals(m.format)
                    || !context.scenario().equals(m.scenarioId)
                    || !context.recording().equals(m.recordingId)
                    || !CapturePolicy.safeLabel(m.executionId)
                    || !CapturePolicy.safeLabel(m.producer)
                    || !CapturePolicy.safeLabel(m.producerVersion)
                    || !CapturePolicy.safeLabel(m.policyVersion)
                    || !STREAM.equals(m.eventsPath)
                    || m.outcome == null
                    || m.outcome == Outcome.STARTED
                    || m.eventCount < 0
                    || !digest(m.eventsSha256)
                    || m.payloads == null
                    || m.requestFingerprints == null
                    || m.ruleIds == null
                    || !m.ruleIds.stream().allMatch(CapturePolicy::safeLabel)
                    || new HashSet<>(m.ruleIds).size() != m.ruleIds.size()
                    || m.enabledCategories == null
                    || new HashSet<>(m.enabledCategories).size() != m.enabledCategories.size()
                    || m.enabledCategories.contains(null)) throw context.error(RECORDING_INVALID);
            Instant.parse(m.createdAt);
            if ("INCOMPLETE".equals(m.captureState) || "WRITING".equals(m.captureState))
                throw context.error(RECORDING_INCOMPLETE);
            if (!"VALID".equals(m.captureState)) throw context.error(RECORDING_INVALID);
            return m;
        } catch (EventJson.CodecException failure) {
            throw context.codec(failure);
        } catch (RecordingException failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            throw context.error(RECORDING_INVALID);
        }
    }

    static boolean digest(String value) {
        return value != null && value.matches("[0-9a-f]{64}");
    }

    static String sha(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
