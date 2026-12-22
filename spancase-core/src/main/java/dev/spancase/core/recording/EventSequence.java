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

    private enum Occurrence {
        SINGLE,
        STABLE_KEY,
        POSITIONAL
    }

    private record Operation(String parent, String name) {}

    private record Address(Operation operation, String key, Integer position) {
        Address(Invocation i) {
            this(new Operation(i.parentId(), i.operation()), i.occurrenceKey(), i.position());
        }

        Occurrence policy() {
            if (key != null) return Occurrence.STABLE_KEY;
            return position == null ? Occurrence.SINGLE : Occurrence.POSITIONAL;
        }
    }

    static void validate(List<ExecutionEvent> events, String executionId, Context context) {
        var ids = new HashSet<String>();
        var policies = new HashMap<Operation, Occurrence>();
        var nextPositions = new HashMap<Operation, Integer>();
        var addresses = new HashSet<Address>();
        var latest = new HashMap<String, ExecutionEvent>();
        var groupTargets = new HashMap<String, ExecutionEvent.Target>();
        var pending = new LinkedHashMap<String, Integer>();
        long previous = -1;
        for (int index = 0; index < events.size(); index++) {
            var location = context.at(index + 1);
            ExecutionEvent event = events.get(index);
            if (event == null) throw location.error(RECORDING_INVALID);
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
                                && parent.kind() != Kind.MODEL_RESPONSE))
                    throw location.error(RECORDING_INVALID);
            }
            var address = new Address(invocation);
            var prior = latest.put(invocation.id(), event);
            // Outcomes and grouped retries belong to an existing logical occurrence.
            if (prior == null) {
                var policy = policies.putIfAbsent(address.operation(), address.policy());
                if ((policy != null && policy != address.policy()) || !addresses.add(address))
                    throw location.error(RECORDING_INVALID);
                if (address.policy() == Occurrence.POSITIONAL) {
                    int expected = nextPositions.getOrDefault(address.operation(), 0);
                    if (address.position() != expected) throw location.error(RECORDING_INVALID);
                    nextPositions.put(address.operation(), expected + 1);
                }
            }
            if (event.kind() == Kind.FINAL_OUTPUT) {
                if (prior != null || invocation.attempt() != 0 || index + 1 != events.size())
                    throw location.error(RECORDING_INVALID);
            } else if (event.outcome() == Outcome.STARTED) {
                if (prior == null
                        ? invocation.attempt() != 0
                        : prior.outcome() != Outcome.FAILED
                                || !address.equals(new Address(prior.invocation()))
                                || invocation.attempt() != prior.invocation().attempt() + 1)
                    throw location.error(RECORDING_INVALID);
                // A setup failure can obscure the target of this attempt only. Keep the
                // group's target separate from the opening event used to check its outcome.
                var target = event.target();
                if (prior != null)
                    target =
                            groupTargets
                                    .get(invocation.id())
                                    .retryTarget(target)
                                    .orElseThrow(() -> location.error(RECORDING_INVALID));
                groupTargets.put(invocation.id(), target);
                pending.put(invocation.id(), index + 1);
            } else if (prior == null
                    || pending.remove(invocation.id()) == null
                    || !invocation.equals(prior.invocation())
                    || !event.target().equals(prior.target())
                    || event.provenance() != prior.provenance()) {
                throw location.error(RECORDING_INVALID);
            } else if (event.outcome() == Outcome.SUCCEEDED) {
                groupTargets.remove(invocation.id());
            }
        }
        if (!pending.isEmpty())
            throw context.at(pending.firstEntry().getValue()).error(RECORDING_INCOMPLETE);
    }
}
