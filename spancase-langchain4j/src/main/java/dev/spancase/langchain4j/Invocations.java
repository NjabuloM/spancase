package dev.spancase.langchain4j;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.spancase.core.event.Invocation;
import dev.spancase.core.event.Payload;
import dev.spancase.core.recording.StrategyException;
import java.util.*;

/** Execution-local identity. Framework call IDs are valid only within one model response. */
final class Invocations {
    private record Scope(String parent, String operation) {}

    private record Address(Scope scope, String key, Integer position) {}

    // Delegate names can be arbitrary strings. Never use these values as event labels.
    private record RetryTarget(String provider, String name, String profile) {
        @Override
        public String toString() {
            return "RetryTarget[private]";
        }
    }

    private record Attempt(Invocation invocation, RetryTarget groupTarget, boolean failed) {}

    private final Map<Scope, Operation.Mode> modes = new HashMap<>();
    private final Map<Scope, Integer> counts = new HashMap<>();
    private final Map<Address, Attempt> attempts = new HashMap<>();

    private String parent;
    // Keep the original immutable requests only for the active response, never in the recording.
    private final Map<String, ToolExecutionRequest> tools = new HashMap<>();
    private final Map<String, String> owners = new HashMap<>();
    private final Set<String> ambiguous = new HashSet<>();

    private void closeResponse() {
        parent = null;
        tools.clear();
        owners.clear();
        ambiguous.clear();
    }

    void close() {
        closeResponse();
        attempts.clear();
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

    Invocation startModel(Operation operation, String provider, String name, String profile) {
        closeResponse();
        // A setup failure has no provider and cannot establish or replace a target.
        return start(
                operation,
                provider == null ? null : new RetryTarget(provider, name, profile),
                null);
    }

    Invocation startTool(Operation operation, ToolExecutionRequest tool) {
        if (parent == null || ambiguous.contains(tool.id()) || !tool.equals(tools.get(tool.id()))) {
            throw unresolved();
        }
        return start(operation, new RetryTarget(null, tool.name(), null), tool);
    }

    Invocation replayTool(Operation operation, ToolExecutionRequest tool, boolean liveModel) {
        if (liveModel) {
            // Use capture's per-response ownership and retry checks. Compare the caller's
            // arguments separately in the matcher's pre-consumption callback.
            var proposal = tools.get(tool.id());
            if (proposal == null || ambiguous.contains(tool.id()))
                throw new StrategyException(StrategyException.Code.REPLAY_TOOL_ID_UNRESOLVED);
            return startTool(operation, proposal);
        }
        if (parent == null) throw new IllegalStateException("REPLAY_TOOL_ID_UNRESOLVED");
        // The replay matcher checks the address, name and canonical arguments. Runtime IDs
        // and the original JSON spelling do not select an outcome.
        var invocation = start(operation, new RetryTarget(null, tool.name(), null), null);
        String owner = owners.putIfAbsent(tool.id(), invocation.id());
        if (owner != null && !owner.equals(invocation.id()))
            throw new IllegalStateException("REPLAY_TOOL_ID_UNRESOLVED");
        return invocation;
    }

    // Live call IDs correlate within this response only. The fixture may have entirely different
    // IDs. Compare parsed JSON so key order and decimal spelling do not change the proposal.
    void validateLiveProposal(ToolExecutionRequest request, Payload arguments) {
        var proposal = tools.get(request.id());
        if (!Objects.equals(proposal.name(), request.name())
                || !(arguments instanceof Payload.ObjectValue)
                || !arguments.equals(ChatPayloads.arguments(proposal)))
            throw new StrategyException(StrategyException.Code.REPLAY_TOOL_ID_UNRESOLVED);
    }

    private Invocation start(Operation operation, RetryTarget target, ToolExecutionRequest tool) {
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
            if (prior == null || !prior.failed()) throw invalid();
            if (target == null) target = prior.groupTarget();
            else if (prior.groupTarget() != null && !prior.groupTarget().equals(target))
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

    void complete(Invocation invocation, boolean failed) {
        var scope = new Scope(invocation.parentId(), invocation.operation());
        var address = new Address(scope, invocation.occurrenceKey(), invocation.position());
        // Only failed attempts can be retried. Release the unfiltered target after success.
        var target = failed ? attempts.get(address).groupTarget() : null;
        attempts.put(address, new Attempt(invocation, target, failed));
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("Invalid logical occurrence or grouped retry");
    }

    private static IllegalStateException unresolved() {
        return new IllegalStateException("Tool request has no unique pending model call");
    }
}
