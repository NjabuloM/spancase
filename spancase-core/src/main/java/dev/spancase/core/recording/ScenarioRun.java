package dev.spancase.core.recording;

import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.ExecutionEvent.Provenance;
import java.util.List;
import java.util.Objects;

/** Adapter boundary for a single, sequential test invocation. */
public interface ScenarioRun {
    /** Close the adapter and return its policy-filtered observations, or reject incomplete work. */
    List<ExecutionEvent> finish();

    /** Record-mode bindings. Real delegates must be selected explicitly. */
    record Capture(
            String scenarioId,
            String executionId,
            CapturePolicy policy,
            Provenance model,
            Provenance tool) {
        public Capture {
            Objects.requireNonNull(policy);
            if (policy.optionalLabel(scenarioId) == null
                    || policy.optionalLabel(executionId) == null)
                throw new IllegalArgumentException("Invalid scenario or execution label");
            if (Objects.requireNonNull(model) == Provenance.RECORDED
                    || Objects.requireNonNull(tool) == Provenance.RECORDED)
                throw new IllegalArgumentException("Use replay for recorded interactions");
        }
    }
}
