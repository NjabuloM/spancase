package dev.spancase.core.recording;

/** Fixed diagnostics, safe to report even if a tool request contains private data. */
public final class StrategyException extends IllegalStateException {
    public enum Code {
        EXECUTION_ALREADY_BOUND,
        LIVE_MODEL_NOT_OBSERVED,
        REPLAY_TOOL_ID_UNRESOLVED,
        MODEL_BINDING_MISMATCH,
        OUTPUT_BINDING_MISMATCH,
        TOOL_BINDING_MISMATCH,
        TOOL_EXECUTION_DENIED
    }

    private final Code code;

    public StrategyException(Code code) {
        super(
                code
                        + ". "
                        + switch (code) {
                            case EXECUTION_ALREADY_BOUND ->
                                    "Open a fresh execution for each scenario.";
                            case LIVE_MODEL_NOT_OBSERVED ->
                                    "Invoke the configured live model through the scenario adapter.";
                            case REPLAY_TOOL_ID_UNRESOLVED ->
                                    "Use a pending tool request from the current model response.";
                            case MODEL_BINDING_MISMATCH ->
                                    "Supply a delegate for LIVE and replay settings only for RECORDED.";
                            case OUTPUT_BINDING_MISMATCH ->
                                    "Supply the current application's final output with LIVE provenance.";
                            case TOOL_BINDING_MISMATCH ->
                                    "Bind exactly the configured live or stub tool. RECORDED and DENY accept no delegate.";
                            case TOOL_EXECUTION_DENIED -> "This scenario forbids tool execution.";
                        });
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
