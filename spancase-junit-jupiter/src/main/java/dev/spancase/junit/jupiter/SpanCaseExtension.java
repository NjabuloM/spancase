package dev.spancase.junit.jupiter;

import static dev.spancase.core.contract.ContractResult.Status.*;
import static dev.spancase.core.event.ExecutionEvent.Provenance.RECORDED;

import dev.spancase.core.contract.ContractResult;
import dev.spancase.core.contract.Contracts;
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.ExecutionEvent.Provenance;
import dev.spancase.core.recording.*;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.extension.*;
import org.junit.platform.commons.support.AnnotationSupport;

/** Register one immutable scenario per test class with @RegisterExtension. */
public final class SpanCaseExtension
        implements BeforeEachCallback,
                ParameterResolver,
                TestExecutionExceptionHandler,
                LifecycleMethodExecutionExceptionHandler {
    public enum SkipPolicy {
        REPORT,
        FAIL
    }

    private sealed interface Plan {
        RecordingStore store();

        Contracts contracts();

        String describe(RequestMatcher.DriftPolicy drift);
    }

    private record Candidate(
            RecordingStore store,
            String fixture,
            Contracts contracts,
            Provenance model,
            Provenance tool,
            Function<ScenarioRun.Capture, ? extends ScenarioRun> capture)
            implements Plan {
        @Override
        public String describe(RequestMatcher.DriftPolicy drift) {
            return "mode=RECORD fixture="
                    + fixture
                    + " model="
                    + model
                    + " tool="
                    + tool
                    + " Candidate only.";
        }
    }

    private enum Mode {
        RUN,
        VERIFY,
        DIFF
    }

    private record Run(
            RecordingStore store,
            InteractionPlan interactions,
            Contracts contracts,
            Mode mode,
            Function<InteractionPlan.Execution, ? extends ScenarioRun> adapter)
            implements Plan {
        @Override
        public String describe(RequestMatcher.DriftPolicy drift) {
            boolean recordedModel = interactions.model() == InteractionPlan.Model.RECORDED;
            return "mode="
                    + (mode == Mode.RUN ? recordedModel ? "REPLAY" : "LIVE" : mode.name())
                    + " fixture="
                    + interactions
                            .fixture()
                            .orElse(interactions.usesRecording() ? "baseline" : "none")
                    + " model="
                    + interactions.model()
                    + " tool="
                    + interactions.tool()
                    + (recordedModel ? " drift=" + drift + " Recorded decisions only." : "")
                    + (interactions.tool() == InteractionPlan.Tool.LIVE
                            ? " Real tool execution enabled."
                            : "");
        }
    }

    // Jupiter 5 still closes CloseableResource when automatic AutoCloseable cleanup is disabled.
    @SuppressWarnings("deprecation")
    private record Active(
            SpanCaseExtension extension,
            ExtensionContext context,
            String executionId,
            ScenarioRun run,
            InteractionPlan.Execution execution,
            ScenarioOutput output)
            implements ScenarioRun, AutoCloseable, ExtensionContext.Store.CloseableResource {
        @Override
        public List<ExecutionEvent> finish() {
            return output.appendTo(run.finish());
        }

        ReplaySession session() {
            return execution == null ? null : execution.replay().orElse(null);
        }

        @Override
        public void close() {
            // All AfterEachCallbacks have run, including those registered before SpanCase.
            if (context.getExecutionException().isEmpty()) extension.complete(context, this);
        }
    }

    private final Plan plan;
    private final SkipPolicy skips;
    private final RequestMatcher.DriftPolicy drift;
    private final Normalization normalization;
    private final ExtensionContext.Namespace namespace = ExtensionContext.Namespace.create(this);

    private SpanCaseExtension(Plan plan) {
        this(plan, SkipPolicy.REPORT, RequestMatcher.DriftPolicy.WARN, Normalization.NONE);
    }

    private SpanCaseExtension(
            Plan plan,
            SkipPolicy skips,
            RequestMatcher.DriftPolicy drift,
            Normalization normalization) {
        Objects.requireNonNull(plan.contracts()).validateLabels(plan.store().policy());
        this.plan = plan;
        this.skips = Objects.requireNonNull(skips);
        this.drift = Objects.requireNonNull(drift);
        this.normalization = Objects.requireNonNull(normalization);
    }

    /** Create a new immutable candidate after a successful test body. Never promote it. */
    public static SpanCaseExtension record(
            RecordingStore store,
            String candidate,
            Provenance model,
            Provenance tool,
            Contracts contracts,
            Function<ScenarioRun.Capture, ? extends ScenarioRun> adapter) {
        if (Objects.requireNonNull(model) == RECORDED || Objects.requireNonNull(tool) == RECORDED)
            throw new IllegalArgumentException("Use replay for recorded interactions");
        store.validateRecordingId(candidate);
        return new SpanCaseExtension(
                new Candidate(
                        store, candidate, contracts, model, tool, Objects.requireNonNull(adapter)));
    }

    /** Run with independent strategies without creating or promoting a candidate. */
    public static SpanCaseExtension run(
            RecordingStore store,
            InteractionPlan interactions,
            Contracts contracts,
            Function<InteractionPlan.Execution, ? extends ScenarioRun> adapter) {
        interactions.fixture().ifPresent(store::validateRecordingId);
        return new SpanCaseExtension(
                new Run(store, interactions, contracts, Mode.RUN, Objects.requireNonNull(adapter)));
    }

    /** Verify live model behaviour with stubbed tools by default. */
    public static SpanCaseExtension verify(
            RecordingStore store,
            Contracts contracts,
            Function<InteractionPlan.Execution, ? extends ScenarioRun> adapter) {
        return verify(store, InteractionPlan.live(), contracts, adapter);
    }

    /**
     * Verify live observations against contracts without creating a candidate or changing a
     * baseline.
     */
    public static SpanCaseExtension verify(
            RecordingStore store,
            InteractionPlan interactions,
            Contracts contracts,
            Function<InteractionPlan.Execution, ? extends ScenarioRun> adapter) {
        if (interactions.model() != InteractionPlan.Model.LIVE)
            throw new IllegalArgumentException("Verification requires a live model");
        interactions.fixture().ifPresent(store::validateRecordingId);
        return new SpanCaseExtension(
                new Run(
                        store,
                        interactions,
                        contracts,
                        Mode.VERIFY,
                        Objects.requireNonNull(adapter)));
    }

    /** Compare a live model and stubbed tools with the approved baseline. */
    public static SpanCaseExtension diff(
            RecordingStore store,
            Contracts contracts,
            Function<InteractionPlan.Execution, ? extends ScenarioRun> adapter) {
        return diff(store, InteractionPlan.live(), contracts, Normalization.NONE, adapter);
    }

    /** Report changes separately from contracts. Diff neither records nor promotes. */
    public static SpanCaseExtension diff(
            RecordingStore store,
            InteractionPlan interactions,
            Contracts contracts,
            Normalization normalization,
            Function<InteractionPlan.Execution, ? extends ScenarioRun> adapter) {
        if (interactions.model() != InteractionPlan.Model.LIVE)
            throw new IllegalArgumentException("Diff requires a live model");
        interactions.fixture().ifPresent(store::validateRecordingId);
        return new SpanCaseExtension(
                new Run(store, interactions, contracts, Mode.DIFF, Objects.requireNonNull(adapter)),
                SkipPolicy.REPORT,
                RequestMatcher.DriftPolicy.WARN,
                Objects.requireNonNull(normalization));
    }

    public static SpanCaseExtension replay(
            RecordingStore store,
            String fixture,
            Contracts contracts,
            BiFunction<ReplaySession, String, ? extends ScenarioRun> adapter) {
        Objects.requireNonNull(adapter);
        return run(
                store,
                InteractionPlan.fixture(
                        fixture, InteractionPlan.Model.RECORDED, InteractionPlan.Tool.RECORDED),
                contracts,
                execution ->
                        adapter.apply(execution.replay().orElseThrow(), execution.executionId()));
    }

    public static SpanCaseExtension replayBaseline(
            RecordingStore store,
            Contracts contracts,
            BiFunction<ReplaySession, String, ? extends ScenarioRun> adapter) {
        Objects.requireNonNull(adapter);
        return run(
                store,
                InteractionPlan.baseline(
                        InteractionPlan.Model.RECORDED, InteractionPlan.Tool.RECORDED),
                contracts,
                execution ->
                        adapter.apply(execution.replay().orElseThrow(), execution.executionId()));
    }

    public SpanCaseExtension matching(
            RequestMatcher.DriftPolicy drift, Normalization normalization) {
        if (!(plan instanceof Run run) || !run.interactions().usesRecording())
            throw new IllegalStateException("Matching requires replay");
        return new SpanCaseExtension(plan, skips, drift, normalization);
    }

    public SpanCaseExtension onSkip(SkipPolicy policy) {
        return new SpanCaseExtension(plan, policy, drift, normalization);
    }

    @Override
    public void beforeEach(ExtensionContext context) {
        var store = plan.store();
        if (AnnotationSupport.isAnnotated(context.getRequiredTestMethod(), TestFactory.class))
            throw new ScenarioFailure(
                    "UNSUPPORTED_TEST_FACTORY scenario="
                            + store.scenarioId()
                            + ". Use a separate @Test method for each managed scenario.",
                    List.of());
        var categories = new TreeSet<>(store.policy().enabled());
        var disabled = EnumSet.allOf(CapturePolicy.Category.class);
        disabled.removeAll(categories);
        context.publishReportEntry(
                "spancase.setup",
                "scenario="
                        + store.scenarioId()
                        + " "
                        + plan.describe(drift)
                        + " capture="
                        + categories
                        + " disabled="
                        + disabled
                        + " Sequential, non-streaming. Withheld responses, arguments, results or failures prevent offline substitution."
                        + " Incomplete model requests can prevent drift checks.");
        try {
            String id = UUID.randomUUID().toString();
            InteractionPlan.Execution execution = null;
            ScenarioRun run;
            if (plan instanceof Candidate candidate) {
                run =
                        candidate
                                .capture()
                                .apply(
                                        new ScenarioRun.Capture(
                                                store.scenarioId(),
                                                id,
                                                store.policy(),
                                                candidate.model(),
                                                candidate.tool()));
            } else {
                var selected = (Run) plan;
                execution =
                        selected.mode() == Mode.DIFF
                                ? selected.interactions().openDiff(store, id, normalization)
                                : selected.interactions().open(store, id, drift, normalization);
                execution
                        .comparisonBaseline()
                        .ifPresent(
                                baseline ->
                                        context.publishReportEntry("spancase.baseline", baseline));
                var session = execution.replay().orElse(null);
                if (session != null)
                    context.publishReportEntry(
                            "spancase.recording", session.recording().recordingId());
                run = selected.adapter().apply(execution);
            }
            context.getStore(namespace)
                    .put(
                            Active.class,
                            new Active(
                                    this,
                                    context,
                                    id,
                                    Objects.requireNonNull(run),
                                    execution,
                                    new ScenarioOutput(store, id)));
        } catch (Throwable error) {
            throw ScenarioFailure.safe(store.scenarioId(), error);
        }
    }

    private Active active(ExtensionContext context) {
        return context.getStore(namespace).get(Active.class, Active.class);
    }

    @Override
    public boolean supportsParameter(ParameterContext parameter, ExtensionContext context) {
        var active = active(context);
        var type = parameter.getParameter().getType();
        return active != null && (type == active.run().getClass() || type == ScenarioOutput.class);
    }

    @Override
    public Object resolveParameter(ParameterContext parameter, ExtensionContext context) {
        return parameter.getParameter().getType() == ScenarioOutput.class
                ? active(context).output()
                : active(context).run();
    }

    @Override
    public void handleTestExecutionException(ExtensionContext context, Throwable error) {
        throw failure(active(context), error);
    }

    @Override
    public void handleBeforeEachMethodExecutionException(
            ExtensionContext context, Throwable error) {
        throw failure(active(context), error);
    }

    @Override
    public void handleAfterEachMethodExecutionException(ExtensionContext context, Throwable error) {
        throw failure(active(context), error);
    }

    private ScenarioFailure failure(Active active, Throwable error) {
        if (active != null
                && active.session() != null
                && active.session().firstRejection().isPresent())
            return ScenarioFailure.mismatch(
                    plan.store().scenarioId(), active.session().firstRejection().get());
        return ScenarioFailure.safe(plan.store().scenarioId(), error);
    }

    private void complete(ExtensionContext context, Active active) {
        List<ContractResult> results;
        try {
            if (plan instanceof Candidate candidate) {
                var saved =
                        plan.store()
                                .record(
                                        candidate.fixture(),
                                        active.executionId(),
                                        ExecutionEvent.Outcome.SUCCEEDED,
                                        active.finish(),
                                        RecordingStore.Storage.INLINE);
                results = plan.contracts().evaluate(saved.events());
            } else if (plan instanceof Run run && run.mode() == Mode.DIFF) {
                var comparison = active.execution().diff(active, plan.contracts());
                reportDiff(context, comparison.diff());
                results = comparison.contracts();
            } else if (plan instanceof Run run && run.mode() == Mode.VERIFY) {
                results = active.execution().verify(active, plan.contracts());
            } else {
                var events = active.finish();
                var interactions = ((Run) plan).interactions();
                for (var event : events) {
                    if (!active.executionId().equals(event.executionId())
                            || !plan.store().scenarioId().equals(event.scenarioId()))
                        throw new IllegalStateException("Expected observations from this run");
                    interactions.validateSource(event);
                }
                var session = active.session();
                if (session != null) {
                    if (session.firstRejection().isPresent()) throw new IllegalStateException();
                    session.verifyComplete();
                    for (var warning : session.warnings())
                        context.publishReportEntry(
                                "spancase.warning",
                                warning.code() + " sequence=" + warning.recordedSequence());
                }
                results = plan.contracts().evaluate(events);
            }
        } catch (Throwable error) {
            throw failure(active, error);
        }
        var violations = new ArrayList<String>();
        for (var result : results) {
            var report = result.id() + " " + result.status() + " " + result.findings();
            context.publishReportEntry("spancase.contract", report);
            if (result.status() != PASSED
                    && !(result.status() == SKIPPED && skips == SkipPolicy.REPORT))
                violations.add(report);
        }
        if (!violations.isEmpty())
            throw new ScenarioFailure(
                    "scenario="
                            + plan.store().scenarioId()
                            + " "
                            + String.join(" | ", violations)
                            + ". Review the indicated events, contract limits and permitted capture fields.",
                    results);
    }

    private static void reportDiff(ExtensionContext context, BehaviorDiff diff) {
        context.publishReportEntry(
                "spancase.diff",
                "baseline="
                        + diff.baselineId()
                        + " changes="
                        + diff.changes().size()
                        + " unavailable="
                        + diff.unavailable().size());
        for (var change : diff.changes())
            context.publishReportEntry(
                    "spancase.change",
                    change.category()
                            + (change.kind() == null ? "" : " kind=" + change.kind())
                            + sequences(change.baselineSequence(), change.currentSequence())
                            + (change.before() == null
                                    ? ""
                                    : " before=" + change.before() + " after=" + change.after()));
        for (var gap : diff.unavailable())
            context.publishReportEntry(
                    "spancase.unavailable",
                    gap.category()
                            + " "
                            + gap.reason()
                            + sequences(gap.baselineSequence(), gap.currentSequence())
                            + (gap.baselineAvailability() == null
                                    ? ""
                                    : " baseline=" + gap.baselineAvailability())
                            + (gap.currentAvailability() == null
                                    ? ""
                                    : " current=" + gap.currentAvailability())
                            + ". Check capture settings, input coverage and timing.");
    }

    private static String sequences(Long baseline, Long current) {
        return (baseline == null ? "" : " baselineSequence=" + baseline)
                + (current == null ? "" : " currentSequence=" + current);
    }
}
