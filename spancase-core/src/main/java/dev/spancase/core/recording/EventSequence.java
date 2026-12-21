package dev.spancase.core.recording;

import static dev.spancase.core.recording.RecordingException.Code.*;

import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.ExecutionEvent.Kind;
import dev.spancase.core.event.ExecutionEvent.Outcome;
import dev.spancase.core.event.Invocation;
import dev.spancase.core.recording.RecordingException.Context;
import java.util.*;

/** Validate relationships only once the complete ordered stream is available. */
final class EventSequence {
    private EventSequence() {}

    private record Address(String parent, String operation, String key, Integer position) {
        Address(Invocation i) {
            this(i.parentId(), i.operation(), i.occurrenceKey(), i.position());
        }
    }

    static void validate(List<ExecutionEvent> events, String executionId, Context context) {
        var ids = new HashSet<String>();
        var owners = new HashMap<Address, String>();
        var latest = new HashMap<String, ExecutionEvent>();
        var pending = new LinkedHashMap<String, Integer>();
        long previous = -1;
        for (int index = 0; index < events.size(); index++) {
            var location = context.at(index + 1);
            ExecutionEvent event = events.get(index);
            Invocation invocation = event.invocation();
            if (!context.scenario().equals(event.scenarioId())
                    || !executionId.equals(event.executionId())
                    || !ids.add(event.eventId())
                    || event.sequence() <= previous) throw location.error(RECORDING_INVALID);
            previous = event.sequence();
            if (invocation.parentId() != null) {
                var parent = latest.get(invocation.parentId());
                if (parent == null
                        || (event.target() instanceof ExecutionEvent.Tool
                                && !(parent.target() instanceof ExecutionEvent.Model)))
                    throw location.error(RECORDING_INVALID);
            }
            var address = new Address(invocation);
            String owner = owners.putIfAbsent(address, invocation.id());
            if (owner != null && !owner.equals(invocation.id()))
                throw location.error(RECORDING_INVALID);
            var prior = latest.put(invocation.id(), event);
            if (event.kind() == Kind.FINAL_OUTPUT) {
                if (prior != null || invocation.attempt() != 0 || index + 1 != events.size())
                    throw location.error(RECORDING_INVALID);
            } else if (event.outcome() == Outcome.STARTED) {
                if (prior == null
                        ? invocation.attempt() != 0
                        : prior.outcome() != Outcome.FAILED
                                || !address.equals(new Address(prior.invocation()))
                                || invocation.attempt() != prior.invocation().attempt() + 1
                                || !event.target().equals(prior.target()))
                    throw location.error(RECORDING_INVALID);
                pending.put(invocation.id(), index + 1);
            } else if (prior == null
                    || pending.remove(invocation.id()) == null
                    || !invocation.equals(prior.invocation())
                    || !event.target().equals(prior.target())
                    || event.provenance() != prior.provenance()) {
                throw location.error(RECORDING_INVALID);
            }
        }
        if (!pending.isEmpty())
            throw context.at(pending.firstEntry().getValue()).error(RECORDING_INCOMPLETE);
    }
}
