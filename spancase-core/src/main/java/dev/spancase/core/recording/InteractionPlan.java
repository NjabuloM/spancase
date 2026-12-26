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
        return new Execution(store, executionId, drift, normalization);
    }

    /** A single use of the plan. A baseline is resolved once, before any calls. */
    public final class Execution {
        private final RecordingStore store;
        private final String executionId;
        private final ReplaySession session;
        private boolean bound;

        private Execution(
                RecordingStore store,
                String id,
                RequestMatcher.DriftPolicy drift,
                Normalization normalization) {
            this.store = Objects.requireNonNull(store);
            if (store.policy().optionalLabel(id) == null)
                throw new IllegalArgumentException("Invalid execution label");
            executionId = id;
            session =
                    usesRecording()
                            ? new ReplaySession(
                                    fixture == null
                                            ? store.baselineRecording()
                                            : store.load(fixture),
                                    store.policy(),
                                    drift,
                                    normalization,
                                    InteractionPlan.this)
                            : null;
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
         * Evaluate a finished live run without publishing a recording. A prohibition alone must not
         * turn a missing model call into successful live verification.
         */
        public List<ContractResult> verify(List<ExecutionEvent> observations, Contracts contracts) {
            if (model != Model.LIVE)
                throw new IllegalArgumentException("Verification requires a live model");
            contracts.validateLabels(policy());
            var events = List.copyOf(observations);
            EventSequence.validate(
                    events, executionId, new RecordingException.Context(scenarioId(), "verify", 0));
            events.forEach(InteractionPlan.this::validateSource);
            if (events.stream().noneMatch(event -> event.kind() == Kind.MODEL_REQUEST))
                throw new StrategyException(StrategyException.Code.LIVE_MODEL_NOT_OBSERVED);
            if (session != null) {
                if (session.firstRejection().isPresent())
                    throw new RequestMatcher.Failure(session.firstRejection().orElseThrow());
                session.verifyComplete();
            }
            return contracts.evaluate(events.stream().map(policy()::capture).toList());
        }
    }
}
