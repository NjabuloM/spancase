package dev.spancase.core.contract;

import dev.spancase.core.event.ExecutionEvent;
import java.util.List;
import java.util.Objects;

/** Findings contain only rule codes and references into the evaluated execution. */
public record ContractResult(String id, List<Finding> findings) {
    public enum Status {
        PASSED,
        FAILED,
        NOT_EVALUATED,
        SKIPPED
    }

    public enum Code {
        REQUIRED_CALL_MISSING,
        PROHIBITED_CALL,
        TOO_FEW_CALLS,
        TOO_MANY_CALLS,
        PREREQUISITE_MISSING,
        TOOL_NOT_ALLOWED,
        UNEXPECTED_TOOL_ERROR,
        UNEXPECTED_MODEL_ERROR,
        DURATION_EXCEEDED,
        ARGUMENT_SCHEMA_VIOLATION,
        OUTPUT_SCHEMA_VIOLATION,
        CONTRACT_EVIDENCE_UNAVAILABLE,
        INTENTIONALLY_SKIPPED
    }

    public enum EvidenceGap {
        NO_OBSERVATIONS,
        CLOCK_REVERSED,
        MISSING_FINAL_OUTPUT,
        INCOMPLETE_PAYLOAD
    }

    /** Sequence and kind are absent when there is no corresponding event. */
    public record Finding(Code code, Long sequence, ExecutionEvent.Kind kind, EvidenceGap gap) {
        public Finding {
            Objects.requireNonNull(code);
            if ((code == Code.CONTRACT_EVIDENCE_UNAVAILABLE) != (gap != null))
                throw new IllegalArgumentException("Invalid evidence gap");
            if ((sequence == null) != (kind == null) || (sequence != null && sequence < 0))
                throw new IllegalArgumentException("Invalid event reference");
        }

        static Finding at(Code code, ExecutionEvent event) {
            return finding(code, event, null);
        }

        static Finding unavailable(EvidenceGap gap, ExecutionEvent event) {
            return finding(Code.CONTRACT_EVIDENCE_UNAVAILABLE, event, gap);
        }

        private static Finding finding(Code code, ExecutionEvent event, EvidenceGap gap) {
            return event == null
                    ? new Finding(code, null, null, gap)
                    : new Finding(code, event.sequence(), event.kind(), gap);
        }

        public Status status() {
            return switch (code) {
                case CONTRACT_EVIDENCE_UNAVAILABLE -> Status.NOT_EVALUATED;
                case INTENTIONALLY_SKIPPED -> Status.SKIPPED;
                default -> Status.FAILED;
            };
        }
    }

    public ContractResult {
        Contracts.checkLabel(id);
        findings = List.copyOf(findings);
    }

    /** An observed violation takes precedence, without losing gaps in other attempts. */
    public Status status() {
        if (findings.isEmpty()) return Status.PASSED;
        if (findings.stream().anyMatch(f -> f.status() == Status.FAILED)) return Status.FAILED;
        if (findings.stream().anyMatch(f -> f.status() == Status.NOT_EVALUATED))
            return Status.NOT_EVALUATED;
        return Status.SKIPPED;
    }
}
