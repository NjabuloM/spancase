package dev.spancase.junit.jupiter;

import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.Invocation;
import dev.spancase.core.event.Payload;
import dev.spancase.core.recording.RecordingStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Optional test parameter for the value produced by the application, including during replay. */
public final class ScenarioOutput {
    private static final String OUTPUT = "final-output";
    private final RecordingStore store;
    private final String executionId;
    private final Thread owner = Thread.currentThread();
    private Payload approved;
    private Instant submitted;

    ScenarioOutput(RecordingStore store, String executionId) {
        this.store = store;
        this.executionId = executionId;
    }

    /** Supply one final application output. Only the policy-approved form is retained. */
    public void submit(Payload value) {
        if (Thread.currentThread() != owner || approved != null)
            throw new IllegalStateException("Submit once on the scenario thread");
        submitted = Instant.now();
        approved =
                store.policy().capture(event(OUTPUT, 0, Objects.requireNonNull(value))).payload();
    }

    private ExecutionEvent event(String name, long sequence, Payload value) {
        return new ExecutionEvent(
                store.scenarioId(),
                executionId,
                name,
                sequence,
                new Invocation(name, null, name, null, null, 0),
                ExecutionEvent.Kind.FINAL_OUTPUT,
                ExecutionEvent.Provenance.LIVE,
                null,
                submitted,
                null,
                null,
                value);
    }

    List<ExecutionEvent> appendTo(List<ExecutionEvent> events) {
        if (approved == null) return events;
        var used = new HashSet<String>();
        for (var event : events) {
            if (event.kind() == ExecutionEvent.Kind.FINAL_OUTPUT)
                throw new IllegalStateException("Duplicate application output");
            used.add(event.eventId());
            used.add(event.invocation().id());
            used.add(event.invocation().operation());
        }
        String name = OUTPUT;
        for (int suffix = 1; used.contains(name); suffix++) name = OUTPUT + "-" + suffix;
        var result = new ArrayList<>(events);
        result.add(
                event(
                        name,
                        events.isEmpty() ? 0 : Math.incrementExact(events.getLast().sequence()),
                        approved));
        return List.copyOf(result);
    }
}
