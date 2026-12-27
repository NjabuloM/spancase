package dev.spancase.core.recording;

import static dev.spancase.core.recording.RecordingException.Code.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import dev.spancase.core.contract.Contracts;
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.ExecutionEvent.Outcome;
import dev.spancase.core.recording.RecordingException.Context;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.util.*;

/**
 * Scenario-local immutable candidates beneath a trusted fixture root. Recording never updates a
 * baseline.
 */
public final class RecordingStore {
    public enum Storage {
        INLINE,
        EXTERNAL
    }

    private final Path root;
    private final String scenarioId;
    private final CapturePolicy policy;
    private final Clock clock;

    public RecordingStore(Path root, String scenarioId) {
        this(root, scenarioId, CapturePolicy.metadataOnly());
    }

    public RecordingStore(Path root, String scenarioId, CapturePolicy policy) {
        this(root, scenarioId, policy, Clock.systemUTC());
    }

    RecordingStore(Path root, String scenarioId, CapturePolicy policy, Clock clock) {
        this.root = Objects.requireNonNull(root);
        this.policy = Objects.requireNonNull(policy);
        this.clock = Objects.requireNonNull(clock);
        checkId(scenarioId, new Context("unknown", "unknown", 0));
        this.scenarioId = scenarioId;
    }

    public Recording record(String executionId, Outcome outcome, List<ExecutionEvent> events) {
        return record(UUID.randomUUID().toString(), executionId, outcome, events, Storage.INLINE);
    }

    public Recording record(
            String recordingId,
            String executionId,
            Outcome outcome,
            List<ExecutionEvent> events,
            Storage storage) {
        var context = context(recordingId);
        if (outcome == null
                || outcome == Outcome.STARTED
                || executionId == null
                || events == null
                || storage == null) throw context.error(RECORDING_INCOMPLETE);
        policy.requireLabel(executionId, context);
        // Validate one snapshot before masking can make conflicting targets look identical.
        var approved = new ArrayList<>(events);
        EventSequence.validate(approved, executionId, context);
        for (int i = 0; i < approved.size(); i++)
            approved.set(i, policy.apply(approved.get(i), true, context.at(i + 1)));
        EventSequence.validate(approved, executionId, context);

        Path stage = null;
        try {
            Path directory = directory(true, context);
            stage = Files.createTempDirectory(directory, ".stage-");
            var bundle = new Bundle(context, policy);
            bundle.write(
                    stage,
                    executionId,
                    outcome,
                    approved,
                    storage == Storage.EXTERNAL,
                    clock.instant());
            Recording candidate = bundle.read(stage);
            if (!approved.equals(candidate.events())) throw context.error(RECORDING_INVALID);
            Publication.publish(directory, stage, context);
            stage = null;
            return candidate;
        } catch (RecordingException error) {
            throw error;
        } catch (IOException | RuntimeException error) {
            throw context.error(RECORDING_IO_ERROR);
        } finally {
            if (stage != null) discard(stage);
        }
    }

    /**
     * Revalidate the original bytes on every load. Never discover staging directories as
     * candidates.
     */
    public Recording load(String recordingId) {
        return snapshot(recordingId).recording();
    }

    private Bundle.Snapshot snapshot(String recordingId) {
        Context context = context(recordingId);
        try {
            return new Bundle(context, policy)
                    .snapshot(directory(false, context).resolve(recordingId));
        } catch (NoSuchFileException missing) {
            throw context.error(RECORDING_INCOMPLETE);
        } catch (IOException | SecurityException failure) {
            throw context.error(RECORDING_IO_ERROR);
        }
    }

    public String scenarioId() {
        return scenarioId;
    }

    public CapturePolicy policy() {
        return policy;
    }

    /**
     * The caller explicitly approves this candidate. An empty set requires the same explicit
     * action.
     */
    public Baseline update(String recordingId, Contracts contracts) {
        return update(recordingId, contracts, Baseline::atomicMove);
    }

    Baseline update(String recordingId, Contracts contracts, Baseline.Move move) {
        var context = context(recordingId);
        contracts.validateLabels(policy);
        var baseline = Baseline.approve(snapshot(recordingId), contracts, context);
        try {
            baseline.publish(directory(false, context), context, move);
            return baseline;
        } catch (IOException | SecurityException failed) {
            throw context.error(RECORDING_IO_ERROR);
        }
    }

    private record Selection(Baseline pointer, Recording recording) {}

    private Selection selectBaseline() {
        var context = new Context(scenarioId, "unknown", 0);
        try {
            Path recordings = directory(false, context);
            var pointer = Baseline.read(recordings.getParent(), context, policy);
            checkId(pointer.recordingId(), context);
            if (Files.notExists(recordings.resolve(pointer.recordingId()), NOFOLLOW_LINKS))
                throw context.error(BASELINE_MISSING);
            var candidate = snapshot(pointer.recordingId());
            if (!pointer.schemaVersion().equals(candidate.schemaVersion()))
                throw context.error(BASELINE_INVALID);
            return new Selection(pointer, candidate.recording());
        } catch (NoSuchFileException missing) {
            throw context.error(BASELINE_MISSING);
        } catch (IOException | SecurityException failed) {
            throw context.error(RECORDING_IO_ERROR);
        }
    }

    /** Validate the pointer and its target together on each read. */
    public Baseline baseline() {
        return selectBaseline().pointer();
    }

    Recording baselineRecording() {
        return selectBaseline().recording();
    }

    /** Review a sealed candidate against the approved recording without promoting it. */
    public BehaviorDiff diff(String recordingId, Normalization normalization) {
        var baseline = baselineRecording();
        var candidate = load(recordingId);
        return new DiffEngine(normalization)
                .compare(baseline, candidate.events(), candidate.outcome());
    }

    public ReplaySession replayBaseline(
            RequestMatcher.DriftPolicy drift, Normalization normalization) {
        return new ReplaySession(baselineRecording(), policy, drift, normalization);
    }

    /** Open a fresh matcher for one incoming execution. Model drift warns by default. */
    public RequestMatcher matcher(String recordingId) {
        return matcher(recordingId, RequestMatcher.DriftPolicy.WARN, Normalization.NONE);
    }

    public RequestMatcher matcher(
            String recordingId, RequestMatcher.DriftPolicy drift, Normalization normalization) {
        return new RequestMatcher(load(recordingId), policy, drift, normalization);
    }

    /** Validate one immutable snapshot before any recorded outcome can be consumed. */
    public ReplaySession replay(String recordingId) {
        return replay(recordingId, RequestMatcher.DriftPolicy.WARN, Normalization.NONE);
    }

    public ReplaySession replay(
            String recordingId, RequestMatcher.DriftPolicy drift, Normalization normalization) {
        return new ReplaySession(load(recordingId), policy, drift, normalization);
    }

    /**
     * Structural promotion gate. Contract re-evaluation and pointer installation belong to update.
     */
    public Recording forPromotion(String recordingId, Set<ExecutionEvent.Kind> requiredPayloads) {
        Recording candidate = load(recordingId);
        candidate.requirePayloads(requiredPayloads);
        return candidate;
    }

    public void validateRecordingId(String recordingId) {
        context(recordingId);
    }

    private Context context(String recordingId) {
        checkId(recordingId, new Context(scenarioId, "unknown", 0));
        return new Context(scenarioId, recordingId, 0);
    }

    private void checkId(String id, Context context) {
        if (id == null
                || !id.matches("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127}")
                || id.endsWith(".")
                || id.matches("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?"))
            throw context.error(RECORDING_INVALID);
        policy.requireLabel(id, context);
    }

    private Path directory(boolean create, Context context) throws IOException {
        if (create) Files.createDirectories(root);
        Path current = root.toRealPath();
        for (String component : List.of(scenarioId, "recordings")) {
            current = current.resolve(component);
            if (create) {
                try {
                    Files.createDirectory(current);
                } catch (FileAlreadyExistsException existing) {
                    // Check the existing component without following links.
                }
            }
            if (!Files.readAttributes(current, BasicFileAttributes.class, NOFOLLOW_LINKS)
                            .isDirectory()
                    || !current.toRealPath().equals(current))
                throw context.error(RECORDING_INVALID);
        }
        return current.toRealPath();
    }

    private static void discard(Path stage) {
        try {
            Files.walkFileTree(
                    stage,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attributes)
                                throws IOException {
                            Files.delete(file);
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult postVisitDirectory(Path dir, IOException error)
                                throws IOException {
                            Files.delete(dir);
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (IOException | SecurityException ignored) {
            // The unaddressable temporary directory can be cleaned up later.
        }
    }
}
