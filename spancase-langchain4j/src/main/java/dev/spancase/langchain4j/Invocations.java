package dev.spancase.langchain4j;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.Invocation;
import java.util.*;

/** Execution-local identity. Framework call IDs are valid only within one model response. */
final class Invocations {
    private record Scope(String parent, String operation) {}

    private record Address(Scope scope, String key, Integer position) {}

    private record Attempt(Invocation invocation, ExecutionEvent.Target target, boolean failed) {}

    private final Map<Scope, Operation.Mode> modes = new HashMap<>();
    private final Map<Scope, Integer> counts = new HashMap<>();
    private final Map<Address, Attempt> attempts = new HashMap<>();

    private String parent;
    // Keep the original immutable requests only for the active response, never in the recording.
    private final Map<String, ToolExecutionRequest> tools = new HashMap<>();
    private final Map<String, String> owners = new HashMap<>();
    private final Set<String> ambiguous = new HashSet<>();

    void closeResponse() {
        parent = null;
        tools.clear();
        owners.clear();
        ambiguous.clear();
    }

    void consumed(String callId) {
        tools.remove(callId);
        owners.remove(callId);
    }

    void response(Invocation model, List<ToolExecutionRequest> requests) {
        parent = model.id();
        for (var request : requests) {
            if (tools.put(request.id(), request) != null) ambiguous.add(request.id());
        }
    }

    Invocation start(Operation operation, ExecutionEvent.Target target, ToolExecutionRequest tool) {
        if (tool == null) {
            // A new turn closes the previous response's sequential tool window.
            closeResponse();
        } else if (parent == null
                || ambiguous.contains(tool.id())
                || !tool.equals(tools.get(tool.id()))) {
            throw unresolved();
        }

        var scope = new Scope(parent, operation.name());
        var mode = modes.putIfAbsent(scope, operation.mode());
        if (mode != null && mode != operation.mode()) throw invalid();
        Integer position = null;
        if (operation.mode() == Operation.Mode.POSITIONAL) {
            int next = counts.getOrDefault(scope, 0);
            position = operation.retrying() ? next - 1 : next;
            if (!operation.retrying()) counts.put(scope, next + 1);
        }
        var address = new Address(scope, operation.key(), position);
        var prior = attempts.get(address);
        if (operation.retrying()) {
            if (prior == null || !prior.failed() || !prior.target().permitsRetry(target))
                throw invalid();
        } else if (prior != null) throw invalid();

        var invocation =
                new Invocation(
                        prior == null ? "i" + attempts.size() : prior.invocation().id(),
                        parent,
                        operation.name(),
                        operation.key(),
                        position,
                        prior == null ? 0 : prior.invocation().attempt() + 1);
        if (tool != null) {
            String owner = owners.putIfAbsent(tool.id(), invocation.id());
            if (operation.retrying() ? !invocation.id().equals(owner) : owner != null)
                throw unresolved();
        }
        attempts.put(address, new Attempt(invocation, target, false));
        return invocation;
    }

    void failed(Invocation invocation, ExecutionEvent.Target target) {
        var scope = new Scope(invocation.parentId(), invocation.operation());
        var address = new Address(scope, invocation.occurrenceKey(), invocation.position());
        attempts.put(address, new Attempt(invocation, target, true));
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("Invalid logical occurrence or grouped retry");
    }

    private static IllegalStateException unresolved() {
        return new IllegalStateException("Tool request has no unique pending model call");
    }
}
