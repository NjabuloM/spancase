package dev.spancase.core.recording;

import static dev.spancase.core.contract.ContractResult.Status.*;
import static dev.spancase.core.contract.Contracts.*;
import static dev.spancase.core.event.ExecutionEvent.Outcome.SUCCEEDED;
import static dev.spancase.core.recording.RecordingException.Code.*;
import static dev.spancase.core.recording.RecordingStore.Storage.*;
import static dev.spancase.core.recording.RecordingStoreTest.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.spancase.core.contract.ContractResult;
import dev.spancase.core.event.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BaselineTest {
    @TempDir Path root;

    private Path pointer() {
        return root.resolve("demo/baseline.json");
    }

    @Test
    void explicitUpdateInstallsThenReplacesAndReplayUsesTheSelectedSnapshot() throws Exception {
        var store = store(root);
        fails(BASELINE_MISSING, store::baseline);
        assertFalse(Files.exists(root.resolve("demo")));
        store.record("one", "first", SUCCEEDED, pair("first"), EXTERNAL);
        store.record("two", "second", SUCCEEDED, pair("second"), INLINE);
        var stream = root.resolve("demo/recordings/one/events.jsonl");
        var original = Files.readAllBytes(stream);
        assertFalse(Files.exists(pointer()));
        var first = store.update("one", of());
        assertEquals(first, store.baseline());
        assertTrue(first.results().isEmpty());
        assertEquals(EventJson.CURRENT_VERSION, first.schemaVersion());
        var replay = store.replayBaseline(RequestMatcher.DriftPolicy.FAIL, Normalization.NONE);
        var contracts = of(require("turn", modelCalls()), noToolErrors("errors"));
        var second = store.update("two", contracts);
        assertEquals(Map.of("turn", PASSED, "errors", PASSED), second.results());
        assertEquals(contracts.fingerprint(), second.contractSetFingerprint());
        assertEquals(second, store.baseline());
        assertEquals("two", second.recordingId());
        assertEquals("one", replay.recording().recordingId());
        assertArrayEquals(original, Files.readAllBytes(stream));
        assertFalse(Files.readString(pointer()).contains("country"));
    }

    @Test
    void rechecksStoredEvidenceAndRejectsEveryNonPassingResult() throws Exception {
        var store = new RecordingStore(root, "demo");
        store.record("one", "run", SUCCEEDED, pair("run"), INLINE);
        store.update("one", of());
        var prior = Files.readAllBytes(pointer());
        var output =
                new ExecutionEvent(
                        "demo",
                        "run",
                        "end",
                        0,
                        new Invocation("end", null, "end", null, null, 0),
                        ExecutionEvent.Kind.FINAL_OUTPUT,
                        ExecutionEvent.Provenance.LIVE,
                        null,
                        Instant.EPOCH,
                        null,
                        null,
                        new Payload.Scalar("private"));
        var checks = of(noToolErrors("errors"), output("answer", "{\"type\":\"string\"}"));
        assertEquals(PASSED, checks.evaluate(List.of(output)).getLast().status());
        store.record("two", "run", SUCCEEDED, List.of(output), INLINE);
        var missing = fails(BASELINE_CONTRACTS_UNVERIFIED, () -> store.update("two", checks));
        assertEquals(
                List.of(PASSED, NOT_EVALUATED),
                missing.contractResults().stream().map(ContractResult::status).toList());
        assertEquals(
                SKIPPED,
                fails(
                                BASELINE_CONTRACTS_UNVERIFIED,
                                () -> store.update("two", of(noModelErrors("skip").skipped())))
                        .contractResults()
                        .getFirst()
                        .status());
        assertEquals(
                FAILED,
                fails(
                                BASELINE_CANDIDATE_INELIGIBLE,
                                () -> store.update("two", of(require("model", modelCalls()))))
                        .contractResults()
                        .getFirst()
                        .status());
        Files.writeString(root.resolve("demo/recordings/two/events.jsonl"), "private");
        fails(RECORDING_INVALID, () -> store.update("two", of()));
        assertArrayEquals(prior, Files.readAllBytes(pointer()));
    }

    @Test
    void unsupportedInstallAndReplacementNeverCopyOrDeleteThePointer() throws Exception {
        var store = store(root);
        store.record("a", "run", SUCCEEDED, pair("run"), INLINE);
        store.record("b", "run", SUCCEEDED, pair("run"), INLINE);
        Baseline.Move unsupported =
                (staged, target) -> {
                    assertEquals(target.getParent(), staged.getParent());
                    assertTrue(Files.isRegularFile(staged));
                    try (var channel =
                            FileChannel.open(
                                    root.resolve("demo/recordings/.spancase-publish.lock"),
                                    StandardOpenOption.WRITE)) {
                        assertThrows(OverlappingFileLockException.class, channel::tryLock);
                    }
                    throw new AtomicMoveNotSupportedException("private", "target", "unsupported");
                };
        fails(BASELINE_ATOMIC_MOVE_UNSUPPORTED, () -> store.update("a", of(), unsupported));
        assertFalse(Files.exists(pointer()));
        store.update("a", of());
        var prior = Files.readAllBytes(pointer());
        fails(BASELINE_ATOMIC_MOVE_UNSUPPORTED, () -> store.update("b", of(), unsupported));
        assertArrayEquals(prior, Files.readAllBytes(pointer()));
        try (var files = Files.list(pointer().getParent())) {
            assertEquals(2, files.count());
        }
    }

    @Test
    void rejectsMissingOrMalformedPointersWithoutFallback() throws Exception {
        var store = store(root);
        store.record("good", "run", SUCCEEDED, pair("run"), INLINE);
        store.update("good", of(require("call", modelCalls())));
        var pointer = Files.readString(pointer());
        Files.writeString(pointer(), pointer.replace("\"good\"", "\"gone\""));
        fails(BASELINE_MISSING, store::baseline);
        for (var invalid :
                List.of(
                        "private",
                        pointer.replace("PASSED", "SKIPPED"),
                        pointer.replace(EventJson.CURRENT_VERSION, "0.0.1"))) {
            Files.writeString(pointer(), invalid);
            fails(BASELINE_INVALID, store::baseline);
        }
    }

    @Test
    void fingerprintsIncludeDeclarationsAndIgnoreOrder() {
        var lookup = require("call", tool("lookup"));
        var budget = atMost("limit", modelCalls(), 2);
        var hash = of(lookup, budget).fingerprint();
        assertEquals(hash, of(budget, lookup).fingerprint());
        assertNotEquals(hash, of(lookup, atMost("limit", modelCalls(), 3)).fingerprint());
        assertNotEquals(hash, of(require("call", operation("lookup")), budget).fingerprint());
        assertNotEquals(hash, of(lookup.skipped(), budget).fingerprint());
        assertEquals(
                of(output("id", "{\"minLength\":2,\"type\":\"string\"}")).fingerprint(),
                of(output("id", "{ \"type\":\"string\", \"minLength\":2 }")).fingerprint());
        assertNotEquals(
                of(output("id", "/a", "true")).fingerprint(),
                of(output("id", "/b", "true")).fingerprint());
    }
}
