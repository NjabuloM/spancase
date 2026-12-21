package dev.spancase.core.recording;

import dev.spancase.core.event.EventJson;
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.Payload;
import java.util.Optional;

/**
 * Safe diagnostics. Event numbers are one-based positions in the stream, zero for bundle errors.
 */
public final class RecordingException extends RuntimeException {
    public enum Code {
        CAPTURE_POLICY_ERROR,
        RECORDING_INVALID,
        RECORDING_LIMIT_EXCEEDED,
        RECORDING_INCOMPLETE,
        RECORDING_SCHEMA_UNSUPPORTED,
        RECORDING_PAYLOAD_UNAVAILABLE,
        RECORDING_ID_COLLISION,
        PUBLICATION_LOCK_UNAVAILABLE,
        RECORDING_ATOMIC_MOVE_UNSUPPORTED,
        RECORDING_IO_ERROR;

        private String advice() {
            return switch (this) {
                case CAPTURE_POLICY_ERROR -> "Check the capture rules and safe labels.";
                case RECORDING_INVALID ->
                        "Check the manifest, event structure and integrity digests.";
                case RECORDING_LIMIT_EXCEEDED -> "Reduce the size or depth of captured data.";
                case RECORDING_INCOMPLETE -> "Finish capture and seal a new candidate.";
                case RECORDING_SCHEMA_UNSUPPORTED ->
                        "Use a reader that supports the manifest version and features.";
                case RECORDING_PAYLOAD_UNAVAILABLE ->
                        "Record synthetic data with the required fields enabled.";
                case RECORDING_ID_COLLISION -> "Choose a new recording ID.";
                case PUBLICATION_LOCK_UNAVAILABLE ->
                        "Check exclusive lock support and directory permissions.";
                case RECORDING_ATOMIC_MOVE_UNSUPPORTED ->
                        "Use a filesystem that supports atomic directory moves.";
                case RECORDING_IO_ERROR -> "Check filesystem access and available space.";
            };
        }
    }

    record Context(String scenario, String recording, int event) {
        Context at(int number) {
            return new Context(scenario, recording, number);
        }

        RecordingException error(Code code) {
            return new RecordingException(code, this, null, null);
        }

        RecordingException unavailable(ExecutionEvent event) {
            return new RecordingException(
                    Code.RECORDING_PAYLOAD_UNAVAILABLE,
                    this,
                    event.kind(),
                    event.payload().availability());
        }

        RecordingException codec(EventJson.CodecException failure) {
            return error(
                    switch (failure.problem()) {
                        case INVALID -> Code.RECORDING_INVALID;
                        case LIMIT_EXCEEDED -> Code.RECORDING_LIMIT_EXCEEDED;
                        case UNSUPPORTED -> Code.RECORDING_SCHEMA_UNSUPPORTED;
                    });
        }
    }

    private final Code code;
    private final Context context;
    private final ExecutionEvent.Kind kind;
    private final Payload.Availability availability;

    private RecordingException(
            Code code,
            Context context,
            ExecutionEvent.Kind kind,
            Payload.Availability availability) {
        super(
                code
                        + " scenario="
                        + context.scenario()
                        + " recording="
                        + context.recording()
                        + (context.event() == 0 ? "" : " event=" + context.event())
                        + (kind == null ? "" : " kind=" + kind + " availability=" + availability)
                        + ". "
                        + code.advice());
        this.code = code;
        this.context = context;
        this.kind = kind;
        this.availability = availability;
    }

    public Optional<ExecutionEvent.Kind> kind() {
        return Optional.ofNullable(kind);
    }

    public Optional<Payload.Availability> availability() {
        return Optional.ofNullable(availability);
    }

    public Code code() {
        return code;
    }

    public String scenarioId() {
        return context.scenario();
    }

    public String recordingId() {
        return context.recording();
    }

    public int eventNumber() {
        return context.event();
    }
}
