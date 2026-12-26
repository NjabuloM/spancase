package dev.spancase.core.recording;

import static dev.spancase.core.contract.ContractResult.Status.*;
import static dev.spancase.core.recording.RecordingException.Code.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.*;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.json.JsonMapper;
import dev.spancase.core.contract.ContractResult;
import dev.spancase.core.contract.Contracts;
import dev.spancase.core.recording.RecordingException.Context;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/** Approval evidence at publication time. Always evaluate current contracts independently. */
public record Baseline(
        String scenarioId,
        String recordingId,
        String schemaVersion,
        String contractSetFingerprint,
        Map<String, ContractResult.Status> results) {
    private static final JsonMapper JSON =
            JsonMapper.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .enable(
                            DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                            DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS,
                            DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                            DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
                    .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                    .build();

    public Baseline {
        results = Map.copyOf(results);
        if (!Manifest.digest(contractSetFingerprint)
                || results.values().stream().anyMatch(status -> status != PASSED))
            throw new IllegalArgumentException("Invalid baseline approval");
    }

    @Override
    public String toString() {
        return "Baseline[contracts=" + results.size() + "]";
    }

    static Baseline approve(Bundle.Snapshot candidate, Contracts contracts, Context context) {
        var checks = contracts.evaluate(candidate.recording().events());
        if (checks.stream().anyMatch(result -> result.status() == FAILED))
            throw context.rejected(BASELINE_CANDIDATE_INELIGIBLE, checks);
        if (checks.stream().anyMatch(result -> result.status() != PASSED))
            throw context.rejected(BASELINE_CONTRACTS_UNVERIFIED, checks);
        var results = new TreeMap<String, ContractResult.Status>();
        for (var check : checks) results.put(check.id(), check.status());
        return new Baseline(
                context.scenario(),
                context.recording(),
                candidate.schemaVersion(),
                contracts.fingerprint(),
                results);
    }

    static Baseline read(Path directory, Context context, CapturePolicy policy) {
        var file = directory.resolve("baseline.json");
        try {
            if (!Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS)
                    .isRegularFile()) throw context.error(BASELINE_INVALID);
            var node = JSON.readTree(Files.readString(file, StandardCharsets.UTF_8));
            for (var key :
                    List.of("scenarioId", "recordingId", "schemaVersion", "contractSetFingerprint"))
                if (!node.path(key).isTextual()) throw context.error(BASELINE_INVALID);
            var baseline = JSON.treeToValue(node, Baseline.class);
            if (!context.scenario().equals(baseline.scenarioId()))
                throw context.error(BASELINE_INVALID);
            for (var id : baseline.results().keySet()) policy.requireLabel(id, context);
            return baseline;
        } catch (NoSuchFileException missing) {
            throw context.error(BASELINE_MISSING);
        } catch (IOException | RuntimeException invalid) {
            throw context.error(BASELINE_INVALID);
        }
    }

    @FunctionalInterface
    interface Move {
        void install(Path source, Path target) throws IOException;
    }

    static void atomicMove(Path source, Path target) throws IOException {
        Files.move(source, target, ATOMIC_MOVE, REPLACE_EXISTING);
    }

    void publish(Path recordings, Context context, Move move) {
        var directory = recordings.getParent();
        var target = directory.resolve("baseline.json");
        Path temp = null;
        try {
            var bytes = JSON.writeValueAsString(this) + "\n";
            temp = Files.createTempFile(directory, ".spancase-baseline-", ".tmp");
            Files.writeString(temp, bytes, StandardCharsets.UTF_8);
            var staged = temp;
            Publication.locked(
                    recordings,
                    context,
                    () -> {
                        try {
                            try {
                                if (!Files.readAttributes(
                                                target, BasicFileAttributes.class, NOFOLLOW_LINKS)
                                        .isRegularFile()) throw context.error(BASELINE_INVALID);
                            } catch (NoSuchFileException absent) {
                                // Installation and replacement both require a single atomic move.
                            }
                            move.install(staged, target);
                        } catch (AtomicMoveNotSupportedException
                                | FileAlreadyExistsException
                                | UnsupportedOperationException unsupported) {
                            throw context.error(BASELINE_ATOMIC_MOVE_UNSUPPORTED);
                        } catch (IOException | SecurityException failed) {
                            throw context.error(RECORDING_IO_ERROR);
                        }
                    });
            temp = null;
        } catch (IOException | SecurityException failed) {
            throw context.error(RECORDING_IO_ERROR);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException | SecurityException ignored) {
                    // A stale temporary pointer cannot be selected as a baseline.
                }
            }
        }
    }
}
