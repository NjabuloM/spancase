package dev.spancase.core.recording;

/** Fixed diagnostics, safe to report even if a tool request contains private data. */
public final class StrategyException extends IllegalStateException {
    public enum Code {
        MODEL_BINDING_MISMATCH,
        TOOL_BINDING_MISMATCH,
        TOOL_EXECUTION_DENIED
    }

    private final Code code;

    public StrategyException(Code code) {
        super(
                code
                        + ". "
                        + switch (code) {
                            case MODEL_BINDING_MISMATCH -> "Supply a model delegate only for LIVE.";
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
