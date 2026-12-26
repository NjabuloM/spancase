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

    private record Plan(
            RecordingStore store,
            String fixture,
            Contracts contracts,
            Provenance model,
            Provenance tool,
            Function<ScenarioRun.Capture, ? extends ScenarioRun> capture,
            BiFunction<ReplaySession, String, ? extends ScenarioRun> replay) {
        Plan {
            Objects.requireNonNull(contracts).validateLabels(store.policy());
            if (fixture != null) store.validateRecordingId(fixture);
        }

        boolean recording() {
            return capture != null;
        }
    }

    // Jupiter 5 still closes CloseableResource when automatic AutoCloseable cleanup is disabled.
    @SuppressWarnings("deprecation")
    private record Active(
            SpanCaseExtension extension,
            ExtensionContext context,
            String executionId,
            ScenarioRun run,
            ReplaySession session,
            ScenarioOutput output)
            implements AutoCloseable, ExtensionContext.Store.CloseableResource {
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
        return new SpanCaseExtension(
                new Plan(
                        store,
                        Objects.requireNonNull(candidate),
                        contracts,
                        model,
                        tool,
                        Objects.requireNonNull(adapter),
                        null));
    }

    public static SpanCaseExtension replay(
            RecordingStore store,
            String fixture,
            Contracts contracts,
            BiFunction<ReplaySession, String, ? extends ScenarioRun> adapter) {
        return new SpanCaseExtension(
                new Plan(
                        store,
                        Objects.requireNonNull(fixture),
                        contracts,
                        RECORDED,
                        RECORDED,
                        null,
                        Objects.requireNonNull(adapter)));
    }

    public static SpanCaseExtension replayBaseline(
            RecordingStore store,
            Contracts contracts,
            BiFunction<ReplaySession, String, ? extends ScenarioRun> adapter) {
        return new SpanCaseExtension(
                new Plan(
                        store,
                        null,
                        contracts,
                        RECORDED,
                        RECORDED,
                        null,
                        Objects.requireNonNull(adapter)));
    }

    public SpanCaseExtension matching(
            RequestMatcher.DriftPolicy drift, Normalization normalization) {
        if (plan.recording()) throw new IllegalStateException("Matching requires replay");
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
                        + " mode="
                        + (plan.recording() ? "RECORD" : "REPLAY")
                        + " fixture="
                        + (plan.fixture() == null ? "baseline" : plan.fixture())
                        + " model="
                        + plan.model()
                        + " tool="
                        + plan.tool()
                        + " capture="
                        + categories
                        + " disabled="
                        + disabled
                        + (plan.recording()
                                ? " Candidate only."
                                : " drift=" + drift + " Recorded decisions only.")
                        + " Sequential, non-streaming. Withheld responses, arguments, results or failures prevent offline substitution."
                        + " Incomplete model requests can prevent drift checks.");
        try {
            String id = UUID.randomUUID().toString();
            ReplaySession session = null;
            ScenarioRun run;
            if (plan.recording()) {
                run =
                        plan.capture()
                                .apply(
                                        new ScenarioRun.Capture(
                                                store.scenarioId(),
                                                id,
                                                store.policy(),
                                                plan.model(),
                                                plan.tool()));
            } else {
                session =
                        plan.fixture() == null
                                ? store.replayBaseline(drift, normalization)
                                : store.replay(plan.fixture(), drift, normalization);
                context.publishReportEntry("spancase.recording", session.recording().recordingId());
                run = plan.replay().apply(session, id);
            }
            context.getStore(namespace)
                    .put(
                            Active.class,
                            new Active(
                                    this,
                                    context,
                                    id,
                                    Objects.requireNonNull(run),
                                    session,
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
            var events = active.output().appendTo(active.run().finish());
            if (plan.recording()) {
                var saved =
                        plan.store()
                                .record(
                                        plan.fixture(),
                                        active.executionId(),
                                        ExecutionEvent.Outcome.SUCCEEDED,
                                        events,
                                        RecordingStore.Storage.INLINE);
                events = saved.events();
            } else {
                var session = active.session();
                if (session.firstRejection().isPresent()) throw new IllegalStateException();
                session.verifyComplete();
                for (var event : events) {
                    if (!active.executionId().equals(event.executionId())
                            || !plan.store().scenarioId().equals(event.scenarioId()))
                        throw new IllegalStateException("Expected observations from this replay");
                }
                for (var warning : session.warnings())
                    context.publishReportEntry(
                            "spancase.warning",
                            warning.code() + " sequence=" + warning.recordedSequence());
            }
            results = plan.contracts().evaluate(events);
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
}
