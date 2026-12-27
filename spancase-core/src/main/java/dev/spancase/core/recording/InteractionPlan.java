package dev.spancase.core.recording;

import dev.spancase.core.contract.ContractResult;
import dev.spancase.core.contract.Contracts;
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.ExecutionEvent.Kind;
import dev.spancase.core.event.ExecutionEvent.Provenance;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Independent sources for one execution. Only the selected recorded boundaries consume a fixture.
 */
public final class InteractionPlan {
    public enum Model {
        LIVE,
        RECORDED
    }

    public enum Tool {
        LIVE,
        RECORDED,
        STUBBED,
        DENY
    }

    private final Model model;
    private final Tool tool;
    private final String fixture;

    private InteractionPlan(Model model, Tool tool, String fixture) {
        this.model = Objects.requireNonNull(model);
        this.tool = Objects.requireNonNull(tool);
        this.fixture = fixture;
    }

    /** Live provider with developer-supplied stubs by default. */
    public static InteractionPlan live() {
        return live(Tool.STUBBED);
    }

    public static InteractionPlan live(Tool tool) {
        if (tool == Tool.RECORDED)
            throw new IllegalArgumentException("Select a fixture or baseline for recorded tools");
        return new InteractionPlan(Model.LIVE, tool, null);
    }

    public static InteractionPlan fixture(String id, Model model, Tool tool) {
        return recorded(model, tool, Objects.requireNonNull(id));
    }

    public static InteractionPlan baseline(Model model, Tool tool) {
        return recorded(model, tool, null);
    }

    private static InteractionPlan recorded(Model model, Tool tool, String id) {
        if (model != Model.RECORDED && tool != Tool.RECORDED)
            throw new IllegalArgumentException("Select a recorded boundary or use live()");
        return new InteractionPlan(model, tool, id);
    }

    public Model model() {
        return model;
    }

    public Tool tool() {
        return tool;
    }

    public Optional<String> fixture() {
        return Optional.ofNullable(fixture);
    }

    public boolean usesRecording() {
        return model == Model.RECORDED || tool == Tool.RECORDED;
    }

    public boolean replays(Kind kind) {
        return switch (kind) {
            case MODEL_REQUEST, MODEL_RESPONSE, MODEL_ERROR -> model == Model.RECORDED;
            case TOOL_CALL, TOOL_RESULT, TOOL_ERROR -> tool == Tool.RECORDED;
            case FINAL_OUTPUT -> false;
        };
    }

    /** Verify adapter observations against the declared sources before evaluating contracts. */
    public void validateSource(ExecutionEvent event) {
        switch (event.kind()) {
            case MODEL_REQUEST, MODEL_RESPONSE, MODEL_ERROR -> {
                var expected = model == Model.LIVE ? Provenance.LIVE : Provenance.RECORDED;
                if (event.provenance() != expected)
                    throw new StrategyException(StrategyException.Code.MODEL_BINDING_MISMATCH);
            }
            case TOOL_CALL, TOOL_RESULT, TOOL_ERROR -> {
                var expected =
                        switch (tool) {
                            case LIVE -> Provenance.LIVE;
                            case STUBBED -> Provenance.STUBBED;
                            case RECORDED -> Provenance.RECORDED;
                            case DENY ->
                                    throw new StrategyException(
                                            StrategyException.Code.TOOL_EXECUTION_DENIED);
                        };
                if (event.provenance() != expected)
                    throw new StrategyException(StrategyException.Code.TOOL_BINDING_MISMATCH);
            }
            case FINAL_OUTPUT -> {
                /* The application supplies this value. */
            }
        }
    }

    public Execution open(RecordingStore store, String executionId) {
        return open(store, executionId, RequestMatcher.DriftPolicy.WARN, Normalization.NONE);
    }

    public Execution open(
            RecordingStore store,
            String executionId,
            RequestMatcher.DriftPolicy drift,
            Normalization normalization) {
        return new Execution(store, executionId, drift, normalization, null);
    }

    /** Pin the approved baseline before the application or any model delegate runs. */
    public Execution openDiff(
            RecordingStore store, String executionId, Normalization normalization) {
        if (model != Model.LIVE) throw new IllegalArgumentException("Diff requires a live model");
        return new Execution(
                store,
                executionId,
                RequestMatcher.DriftPolicy.WARN,
                normalization,
                store.baselineRecording());
    }

    /** Changes are observations. Only the independently evaluated contracts define violations. */
    public record DiffResult(BehaviorDiff diff, List<ContractResult> contracts) {
        public DiffResult {
            contracts = List.copyOf(contracts);
        }
    }

    /** A single use of the plan. A baseline is resolved once, before any calls. */
    public final class Execution {
        private final RecordingStore store;
        private final String executionId;
        private final ReplaySession session;
        private final Recording baseline;
        private final Normalization normalization;
        private boolean bound;

        private Execution(
                RecordingStore store,
                String id,
                RequestMatcher.DriftPolicy drift,
                Normalization normalization,
                Recording baseline) {
            this.store = Objects.requireNonNull(store);
            this.baseline = baseline;
            this.normalization = Objects.requireNonNull(normalization);
            if (store.policy().optionalLabel(id) == null)
                throw new IllegalArgumentException("Invalid execution label");
            executionId = id;
            session =
                    usesRecording()
                            ? new ReplaySession(
                                    replaySource(),
                                    store.policy(),
                                    drift,
                                    normalization,
                                    InteractionPlan.this)
                            : null;
        }

        private Recording replaySource() {
            if (fixture != null) return store.load(fixture);
            return baseline == null ? store.baselineRecording() : baseline;
        }

        public Optional<String> comparisonBaseline() {
            return Optional.ofNullable(baseline).map(Recording::recordingId);
        }

        /** Adapters claim this execution once, after checking their required delegates. */
        public synchronized void claim() {
            if (bound) throw new StrategyException(StrategyException.Code.EXECUTION_ALREADY_BOUND);
            bound = true;
        }

        public InteractionPlan plan() {
            return InteractionPlan.this;
        }

        public String scenarioId() {
            return store.scenarioId();
        }

        public String executionId() {
            return executionId;
        }

        public CapturePolicy policy() {
            return store.policy();
        }

        public Optional<ReplaySession> replay() {
            return Optional.ofNullable(session);
        }

        /**
         * Finish the adapter and verify the current live execution without publishing a recording.
         * For contract evaluation on a diagnostic snapshot, use {@link Contracts#evaluate(List)}.
         */
        public List<ContractResult> verify(ScenarioRun run, Contracts contracts) {
            return contracts.evaluate(finishLive(run, contracts));
        }

        /** Finish once and compare the same observations used for contract evaluation. */
        public DiffResult diff(ScenarioRun run, Contracts contracts) {
            if (baseline == null)
                throw new IllegalStateException("Use openDiff before running the scenario");
            var events = finishLive(run, contracts);
            var diff =
                    new DiffEngine(normalization)
                            .compare(baseline, events, ExecutionEvent.Outcome.SUCCEEDED);
            return new DiffResult(diff, contracts.evaluate(events));
        }

        private List<ExecutionEvent> finishLive(ScenarioRun run, Contracts contracts) {
            if (model != Model.LIVE)
                throw new IllegalArgumentException("Verification requires a live model");
            contracts.validateLabels(policy());
            var events = List.copyOf(run.finish());
            EventSequence.validate(
                    events, executionId, new RecordingException.Context(scenarioId(), "verify", 0));
            boolean modelInvoked = false;
            for (var event : events) {
                validateSource(event);
                if (event.kind() == Kind.FINAL_OUTPUT && event.provenance() != Provenance.LIVE)
                    throw new StrategyException(StrategyException.Code.OUTPUT_BINDING_MISMATCH);
                if (event.kind() == Kind.MODEL_REQUEST
                        && event.target() instanceof ExecutionEvent.Model target
                        && !target.unresolved()) modelInvoked = true;
            }
            if (!modelInvoked)
                throw new StrategyException(StrategyException.Code.LIVE_MODEL_NOT_OBSERVED);
            if (session != null) {
                if (session.firstRejection().isPresent())
                    throw new RequestMatcher.Failure(session.firstRejection().orElseThrow());
                session.verifyComplete();
            }
            return events.stream().map(policy()::capture).toList();
        }
    }
}
