package dev.spancase.langchain4j;

import static dev.spancase.core.event.ExecutionEvent.Kind.*;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.*;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.*;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.tool.*;
import dev.spancase.core.event.*;
import dev.spancase.core.event.ExecutionEvent.*;
import dev.spancase.core.recording.*;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.function.*;

/** One sequential, synchronous execution. Create a new capture and decorators for each run. */
public final class LangChain4jCapture {
    private final String scenarioId;
    private final String executionId;
    private final CapturePolicy policy;
    private final ChatPayloads payloads;
    private final Invocations invocations = new Invocations();
    private final List<ExecutionEvent> events = new ArrayList<>();
    private final Thread owner = Thread.currentThread();
    private boolean active;
    private boolean invalid;
    private boolean published;

    public LangChain4jCapture(String scenarioId, String executionId) {
        this(scenarioId, executionId, CapturePolicy.metadataOnly());
    }

    public LangChain4jCapture(String scenarioId, String executionId, CapturePolicy policy) {
        this.scenarioId = Objects.requireNonNull(scenarioId);
        this.executionId = Objects.requireNonNull(executionId);
        this.policy = Objects.requireNonNull(policy);
        this.payloads = new ChatPayloads(policy);
    }

    /** The operation supplier runs once at each boundary, including follow-up model turns. */
    public ChatModel model(ChatModel delegate, Provenance origin, Supplier<Operation> operation) {
        Objects.requireNonNull(delegate);
        Objects.requireNonNull(origin);
        Objects.requireNonNull(operation);
        return new ChatModel() {
            @Override
            public ChatResponse chat(ChatRequest request) {
                return observe(request, () -> delegate.chat(request));
            }

            @Override
            public ChatResponse chat(ChatRequest request, ChatRequestOptions options) {
                return observe(request, () -> delegate.chat(request, options));
            }

            @Override
            public ChatResponse doChat(ChatRequest request) {
                return observe(request, () -> delegate.doChat(request));
            }

            private ChatResponse observe(ChatRequest request, Supplier<ChatResponse> call) {
                String name = request.modelName();
                if (name == null) name = delegate.defaultRequestParameters().modelName();
                var target = new Model(delegate.provider().name(), policy.optionalLabel(name));
                return invoke(
                        operation,
                        origin,
                        target,
                        null,
                        () -> payloads.request(request),
                        call,
                        payloads::response);
            }

            @Override
            public ChatRequestParameters defaultRequestParameters() {
                return delegate.defaultRequestParameters();
            }

            @Override
            public List<ChatModelListener> listeners() {
                return delegate.listeners();
            }

            @Override
            public ModelProvider provider() {
                return delegate.provider();
            }

            @Override
            public Set<Capability> supportedCapabilities() {
                return delegate.supportedCapabilities();
            }
        };
    }

    /**
     * Preserve both executor entry points, including context, error flags and structured results.
     */
    public ToolExecutor tool(
            ToolExecutor delegate, Provenance origin, Supplier<Operation> operation) {
        Objects.requireNonNull(delegate);
        Objects.requireNonNull(origin);
        Objects.requireNonNull(operation);
        return new ToolExecutor() {
            @Override
            public String execute(ToolExecutionRequest request, Object memoryId) {
                return invoke(
                        operation,
                        origin,
                        new Tool(request.name()),
                        request,
                        () -> ChatPayloads.arguments(request),
                        () -> delegate.execute(request, memoryId),
                        ChatPayloads::result);
            }

            @Override
            public ToolExecutionResult executeWithContext(
                    ToolExecutionRequest request, InvocationContext context) {
                return invoke(
                        operation,
                        origin,
                        new Tool(request.name()),
                        request,
                        () -> ChatPayloads.arguments(request),
                        () -> delegate.executeWithContext(request, context),
                        ChatPayloads::result);
            }
        };
    }

    /** Snapshot of approved observations only. */
    public List<ExecutionEvent> events() {
        checkThread();
        return List.copyOf(events);
    }

    /** Explicitly publish a completed execution, which can include handled failures. */
    public Recording save(
            Path root, String recordingId, Outcome outcome, RecordingStore.Storage storage) {
        checkOpen();
        var recording =
                new RecordingStore(root, scenarioId, policy)
                        .record(recordingId, executionId, outcome, events(), storage);
        published = true;
        return recording;
    }

    private void checkThread() {
        if (Thread.currentThread() != owner)
            throw new IllegalStateException("Capture belongs to another thread");
    }

    private void checkOpen() {
        checkThread();
        if (active || invalid || published)
            throw new IllegalStateException("Capture is busy, invalid or already published");
    }

    private <T> T invoke(
            Supplier<Operation> operation,
            Provenance origin,
            Target target,
            ToolExecutionRequest tool,
            Supplier<Payload> input,
            Supplier<T> delegate,
            Function<T, Payload> output) {
        checkOpen();
        active = true;
        boolean completed = false;
        try {
            var invocation = invocations.start(operation.get(), target, tool);
            record(
                    invocation,
                    origin,
                    target,
                    tool == null ? MODEL_REQUEST : TOOL_CALL,
                    input,
                    null);
            long start = System.nanoTime();
            T result;
            try {
                result = delegate.get();
            } catch (RuntimeException | Error failure) {
                try {
                    record(
                            invocation,
                            origin,
                            target,
                            tool == null ? MODEL_ERROR : TOOL_ERROR,
                            () -> ChatPayloads.failure(failure.getClass().getSimpleName()),
                            elapsed(start));
                    completed = true;
                } catch (RuntimeException captureFailure) {
                    failure.addSuppressed(captureFailure);
                }
                throw failure;
            }
            Duration duration = elapsed(start);
            if (result instanceof ChatResponse response
                    && response.aiMessage().hasToolExecutionRequests())
                invocations.response(invocation, response.aiMessage().toolExecutionRequests());
            if (result instanceof ToolExecutionResult execution && execution.isError()) {
                record(
                        invocation,
                        origin,
                        target,
                        TOOL_ERROR,
                        () -> ChatPayloads.failure("ToolReportedError"),
                        duration);
            } else {
                record(
                        invocation,
                        origin,
                        target,
                        tool == null ? MODEL_RESPONSE : TOOL_RESULT,
                        () -> output.apply(result),
                        duration);
            }
            completed = true;
            return result;
        } finally {
            active = false;
            if (!completed) invalid = true;
        }
    }

    private static Duration elapsed(long start) {
        return Duration.ofNanos(System.nanoTime() - start);
    }

    private void record(
            Invocation invocation,
            Provenance origin,
            Target target,
            Kind kind,
            Supplier<Payload> source,
            Duration duration) {
        int sequence = events.size();
        Instant timestamp = Instant.now();
        Payload payload = ChatPayloads.OMITTED;
        if (policy.captures(kind)) {
            try {
                payload = source.get();
            } catch (RuntimeException unsupported) {
                // Uninspectable data must never be substituted with raw framework text.
                payload = ChatPayloads.WITHHELD;
            }
        }
        var event =
                new ExecutionEvent(
                        scenarioId,
                        executionId,
                        "e" + sequence,
                        sequence,
                        invocation,
                        kind,
                        origin,
                        target,
                        timestamp,
                        duration,
                        null,
                        payload);
        events.add(policy.capture(event));
        if (kind == MODEL_ERROR || kind == TOOL_ERROR) invocations.failed(invocation, target);
    }
}
