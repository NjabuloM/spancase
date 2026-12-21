package dev.spancase.core.recording;

import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.Payload;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A validated candidate filtered through the current policy. Fingerprints are keyed by sequence.
 */
public record Recording(
        String scenarioId,
        String recordingId,
        String executionId,
        ExecutionEvent.Outcome outcome,
        List<ExecutionEvent> events,
        Map<Long, String> requestFingerprints) {
    public Recording {
        events = List.copyOf(events);
        requestFingerprints = Map.copyOf(requestFingerprints);
    }

    /** Require complete evidence for each selected occurrence, including failed retry attempts. */
    public void requirePayloads(Set<ExecutionEvent.Kind> kinds) {
        for (int i = 0; i < events.size(); i++) {
            ExecutionEvent event = events.get(i);
            if (kinds.contains(event.kind())
                    && event.payload().availability() != Payload.Availability.CAPTURED) {
                throw new RecordingException.Context(scenarioId, recordingId, i + 1)
                        .unavailable(event);
            }
        }
    }
}
