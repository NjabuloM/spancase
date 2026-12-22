package dev.spancase.langchain4j;

import static dev.spancase.core.event.ExecutionEvent.Kind.*;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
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
    private final Set<Call> pendingResults = new HashSet<>();
    private final Thread owner = Thread.currentThread();

    private enum State {
        OPEN,
        BUSY,
        INVALID,
        PUBLISHED
    }

    private State state = State.OPEN;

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
            // Let LangChain4j perform its standard parameter merge once and observe the
            // resulting doChat request. A custom overload owns its merge and must run as-is.
            private boolean standard(Class<?>... parameters) {
                try {
                    return delegate.getClass().getMethod("chat", parameters).getDeclaringClass()
                            == ChatModel.class;
                } catch (NoSuchMethodException | SecurityException unknown) {
                    return false;
                }
            }

            @Override
            public String chat(String prompt) {
                if (standard(String.class)) return ChatModel.super.chat(prompt);
                return observe(
                        null,
                        false,
                        () -> ChatRequest.builder().messages(UserMessage.from(prompt)).build(),
                        () -> delegate.chat(prompt),
                        Call::textResponse);
            }

            @Override
            public ChatResponse chat(ChatMessage... messages) {
                if (standard(ChatMessage[].class)) return ChatModel.super.chat(messages);
                return observe(
                        null,
                        false,
                        () -> ChatRequest.builder().messages(messages).build(),
                        () -> delegate.chat(messages),
                        Call::response);
            }

            @Override
            public ChatResponse chat(List<ChatMessage> messages) {
                if (standard(List.class)) return ChatModel.super.chat(messages);
                return observe(
                        null,
                        false,
                        () -> ChatRequest.builder().messages(messages).build(),
                        () -> delegate.chat(messages),
                        Call::response);
            }

            @Override
            public ChatResponse chat(ChatRequest request) {
                if (standard(ChatRequest.class)) return ChatModel.super.chat(request);
                return observe(
                        request.modelName(),
                        false,
                        () -> request,
                        () -> delegate.chat(request),
                        Call::response);
            }

            @Override
            public ChatResponse chat(ChatRequest request, ChatRequestOptions options) {
                if (standard(ChatRequest.class, ChatRequestOptions.class))
                    return ChatModel.super.chat(request, options);
                return observe(
                        request.modelName(),
                        false,
                        () -> request,
                        () -> delegate.chat(request, options),
                        Call::response);
            }

            @Override
            public ChatResponse doChat(ChatRequest request) {
                return observe(
                        request.modelName(),
                        true,
                        () -> request,
                        () -> delegate.doChat(request),
                        Call::response);
            }

            private <T> T observe(
                    String name,
                    boolean effective,
                    Supplier<ChatRequest> request,
                    Supplier<T> call,
                    BiFunction<Call, T, T> finish) {
                var target =
                        new Model(
                                delegate.provider().name(),
                                policy.optionalLabel(name),
                                effective ? "effective-v1" : null);
                return invoke(
                        operation,
                        origin,
                        target,
                        null,
                        () -> payloads.request(request.get(), effective),
                        call,
                        finish);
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
                        Call::toolText);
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
                        Call::toolResult);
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
        checkThread();
        checkOpen();
        if (!pendingResults.isEmpty())
            throw new IllegalStateException("Tool results are still pending");
        var recording =
                new RecordingStore(root, scenarioId, policy)
                        .record(recordingId, executionId, outcome, events(), storage);
        invocations.closeResponse();
        state = State.PUBLISHED;
        return recording;
    }

    private void checkThread() {
        if (Thread.currentThread() != owner)
            throw new IllegalStateException("Capture belongs to another thread");
    }

    private void checkOpen() {
        if (state != State.OPEN)
            throw new IllegalStateException("Capture is busy, invalid or already published");
    }

    private void invalidate() {
        state = State.INVALID;
        pendingResults.clear();
        invocations.closeResponse();
    }

    // BUSY covers a synchronous delegate or supplier, independent of unread sibling results.
    private <T> T runBoundary(Supplier<T> action) {
        checkThread();
        if (state == State.BUSY) invalidate();
        checkOpen();
        state = State.BUSY;
        try {
            return action.get();
        } finally {
            // A captured delegate failure has already completed its call. Any other
            // interruption invalidates the run even if the framework catches it.
            if (state == State.BUSY) invalidate();
        }
    }

    private <T> T invoke(
            Supplier<Operation> operation,
            Provenance origin,
            Target target,
            ToolExecutionRequest tool,
            Supplier<Payload> input,
            Supplier<T> delegate,
            BiFunction<Call, T, T> finish) {
        return runBoundary(
                () -> {
                    if (tool == null && !pendingResults.isEmpty())
                        throw new IllegalStateException(
                                "Read pending tool results before the next model turn");
                    var invocation = invocations.start(operation.get(), target, tool);
                    record(
                            invocation,
                            origin,
                            target,
                            tool == null ? MODEL_REQUEST : TOOL_CALL,
                            input,
                            null);
                    var call =
                            new Call(invocation, origin, target, tool == null ? null : tool.id());
                    var result = call.execute(delegate);
                    return state == State.INVALID ? result : finish.apply(call, result);
                });
    }

    /** The call remains open until the application actually reads a lazy tool result. */
    private final class Call {
        private final Invocation invocation;
        private final Provenance origin;
        private final Target target;
        private final String toolId;
        private final long start = System.nanoTime();

        Call(Invocation invocation, Provenance origin, Target target, String toolId) {
            this.invocation = invocation;
            this.origin = origin;
            this.target = target;
            this.toolId = toolId;
        }

        private <T> T execute(Supplier<T> action) {
            try {
                return action.get();
            } catch (RuntimeException | Error failure) {
                try {
                    complete(
                            target instanceof Model ? MODEL_ERROR : TOOL_ERROR,
                            () -> ChatPayloads.failure(failure.getClass().getSimpleName()));
                } catch (RuntimeException captureFailure) {
                    failure.addSuppressed(captureFailure);
                }
                throw failure;
            }
        }

        private void complete(Kind kind, Supplier<Payload> source) {
            if (state == State.INVALID) return;
            record(
                    invocation,
                    origin,
                    target,
                    kind,
                    source,
                    Duration.ofNanos(System.nanoTime() - start));
            if (kind == TOOL_RESULT) invocations.consumed(toolId);
            pendingResults.remove(this);
            if (state == State.BUSY) state = State.OPEN;
        }

        private ChatResponse response(ChatResponse response) {
            if (response.aiMessage().hasToolExecutionRequests())
                invocations.response(invocation, response.aiMessage().toolExecutionRequests());
            complete(MODEL_RESPONSE, () -> payloads.response(response));
            return response;
        }

        private String textResponse(String text) {
            complete(MODEL_RESPONSE, () -> ChatPayloads.textResponse(text));
            return text;
        }

        private String toolText(String text) {
            complete(TOOL_RESULT, () -> ChatPayloads.result(text));
            return text;
        }

        private ToolExecutionResult toolResult(ToolExecutionResult result) {
            if (result.isError()) {
                complete(TOOL_ERROR, () -> ChatPayloads.failure("ToolReportedError"));
            } else if (!policy.captures(TOOL_RESULT)) {
                complete(TOOL_RESULT, () -> ChatPayloads.OMITTED);
            } else {
                // 1.25.0 exposes no lazy flag. A copy with the supplier removed is valid
                // exactly when the builder already contains eager contents.
                ToolExecutionResult eager;
                try {
                    eager = result.toBuilder().resultTextSupplier(null).build();
                } catch (IllegalArgumentException supplierOnly) {
                    var wrapped =
                            result.toBuilder().resultTextSupplier(() -> readLazy(result)).build();
                    if (state == State.BUSY) {
                        pendingResults.add(this);
                        state = State.OPEN;
                    }
                    return wrapped;
                }
                complete(TOOL_RESULT, () -> ChatPayloads.result(eager.resultContents()));
            }
            return result;
        }

        private String readLazy(ToolExecutionResult original) {
            checkThread();
            if (!pendingResults.contains(this)) return lazyText(original);
            return runBoundary(() -> toolText(execute(() -> lazyText(original))));
        }
    }

    private static String lazyText(ToolExecutionResult original) {
        // A text supplier returning null produces no contents. resultText() rejects that case.
        var contents = original.resultContents();
        return contents.isEmpty() ? null : ((TextContent) contents.getFirst()).text();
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
