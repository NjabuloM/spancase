package dev.spancase.junit.jupiter;

import dev.spancase.core.contract.ContractResult;
import dev.spancase.core.recording.RecordingException;
import dev.spancase.core.recording.RequestMatcher;
import dev.spancase.core.recording.StrategyException;
import java.util.List;
import org.opentest4j.TestAbortedException;

/** A sanitised JUnit failure. Original exceptions and assertion values are never attached. */
public final class ScenarioFailure extends AssertionError {
    private final List<ContractResult> results;

    ScenarioFailure(String message, List<ContractResult> results) {
        super(message);
        this.results = List.copyOf(results);
    }

    public List<ContractResult> contractResults() {
        return results;
    }

    static ScenarioFailure mismatch(String scenario, RequestMatcher.Diagnostic diagnostic) {
        return new ScenarioFailure(
                diagnostic.code()
                        + " scenario="
                        + scenario
                        + (diagnostic.recordedSequence() == null
                                ? ""
                                : " recordedSequence=" + diagnostic.recordedSequence())
                        + (diagnostic.incomingSequence() == null
                                ? ""
                                : " incomingSequence=" + diagnostic.incomingSequence())
                        + (diagnostic.recordedAvailability() == null
                                ? ""
                                : " recordedAvailability=" + diagnostic.recordedAvailability())
                        + (diagnostic.incomingAvailability() == null
                                ? ""
                                : " incomingAvailability=" + diagnostic.incomingAvailability())
                        + switch (diagnostic.code()) {
                            case MODEL_REQUEST_DRIFT -> ". Check the prompt and model settings.";
                            case MODEL_REQUEST_DRIFT_UNAVAILABLE, RECORDING_PAYLOAD_UNAVAILABLE ->
                                    ". Check capture permissions and use a complete synthetic fixture.";
                            default ->
                                    ". Check operation order, call arguments and the selected fixture.";
                        },
                List.of());
    }

    static ScenarioFailure safe(String scenario, Throwable error) {
        if (error instanceof VirtualMachineError fatal) throw fatal;
        if (error instanceof TestAbortedException)
            throw new TestAbortedException("Scenario aborted");
        if (error instanceof RequestMatcher.Failure failure)
            return mismatch(scenario, failure.diagnostic());
        if (error instanceof StrategyException failure)
            return new ScenarioFailure(
                    "scenario=" + scenario + " " + failure.getMessage(), List.of());
        if (error instanceof RecordingException failure) {
            return new ScenarioFailure(
                    failure.code()
                            + " scenario="
                            + scenario
                            + (failure.eventNumber() == 0 ? "" : " event=" + failure.eventNumber())
                            + failure.kind().map(kind -> " kind=" + kind).orElse("")
                            + failure.availability()
                                    .map(state -> " availability=" + state)
                                    .orElse("")
                            + ". "
                            + failure.code().advice(),
                    failure.contractResults());
        }
        return new ScenarioFailure(
                "SCENARIO_EXECUTION_FAILED scenario="
                        + scenario
                        + ". Check adapter setup, application assertions and completion of pending calls.",
                List.of());
    }
}
