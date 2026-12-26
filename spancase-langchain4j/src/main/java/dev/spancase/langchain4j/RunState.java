package dev.spancase.langchain4j;

import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.Invocation;
import dev.spancase.core.recording.StrategyException;
import java.util.*;

/** A single thread, invocation namespace and event sequence across both boundaries. */
final class RunState {
    enum Phase {
        OPEN,
        BUSY,
        INVALID,
        FINISHED
    }

    final Invocations invocations = new Invocations();
    final List<ExecutionEvent> events = new ArrayList<>();
    final Set<Invocation> pending = new HashSet<>();
    private final Thread owner = Thread.currentThread();
    Phase phase = Phase.OPEN;
    private boolean denied;

    void checkThread() {
        if (Thread.currentThread() != owner)
            throw new IllegalStateException("Execution belongs to another thread");
    }

    void checkOpen() {
        checkThread();
        if (denied) throw new StrategyException(StrategyException.Code.TOOL_EXECUTION_DENIED);
        if (phase != Phase.OPEN)
            throw new IllegalStateException("Execution is busy, invalid or finished");
    }

    void begin() {
        checkThread();
        if (phase == Phase.BUSY) invalidate();
        checkOpen();
        phase = Phase.BUSY;
    }

    void requireResultsRead() {
        if (!pending.isEmpty()) throw new IllegalStateException("Tool results are still pending");
    }

    StrategyException deny() {
        checkThread();
        denied = true;
        invalidate();
        return new StrategyException(StrategyException.Code.TOOL_EXECUTION_DENIED);
    }

    void invalidate() {
        phase = Phase.INVALID;
        pending.clear();
        invocations.close();
    }

    void finish() {
        checkOpen();
        requireResultsRead();
        invocations.close();
        phase = Phase.FINISHED;
    }
}
