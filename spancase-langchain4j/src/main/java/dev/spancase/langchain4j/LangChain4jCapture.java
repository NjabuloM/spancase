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
import dev.spancase.langchain4j.RunState.Phase;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.function.*;

/** One sequential, synchronous execution. Create a new capture and decorators for each run. */
public final class LangChain4jCapture implements ScenarioRun {
    private final ScenarioRun.Capture bindings;
    private final String scenarioId;
    private final String executionId;
    private final CapturePolicy policy;
    private final ChatPayloads payloads;
    private final RunState run;
    private final ReplaySession recordedTools;

    public LangChain4jCapture(String scenarioId, String executionId) {
        this(scenarioId, executionId, CapturePolicy.metadataOnly());
    }

    public LangChain4jCapture(String scenarioId, String executionId, CapturePolicy policy) {
        this(scenarioId, executionId, policy, null, new RunState(), null);
    }

    public LangChain4jCapture(ScenarioRun.Capture bindings) {
        this(
                bindings.scenarioId(),
                bindings.executionId(),
                bindings.policy(),
                bindings,
                new RunState(),
                null);
    }

    LangChain4jCapture(InteractionPlan.Execution execution, RunState run) {
        this(
                execution.scenarioId(),
                execution.executionId(),
                execution.policy(),
                null,
                run,
                execution.plan().model() == InteractionPlan.Model.LIVE
                        ? execution.replay().orElse(null)
                        : null);
    }

    private LangChain4jCapture(
            String scenarioId,
            String executionId,
            CapturePolicy policy,
            ScenarioRun.Capture bindings,
            RunState run,
            ReplaySession recordedTools) {
        this.run = run;
        this.recordedTools = recordedTools;
        this.bindings = bindings;
        this.scenarioId = Objects.requireNonNull(scenarioId);
        this.executionId = Objects.requireNonNull(executionId);
        this.policy = Objects.requireNonNull(policy);
        this.payloads = new ChatPayloads(policy);
    }

    /** The operation supplier runs once at each boundary, including follow-up model turns. */
    public ChatModel model(ChatModel delegate, Provenance origin, Supplier<Operation> operation) {
        if (bindings != null && origin != bindings.model())
            throw new IllegalArgumentException("Unexpected model strategy");
        Objects.requireNonNull(delegate);
        Objects.requireNonNull(origin);
        Objects.requireNonNull(operation);
        // A single outer boundary covers construction, default merging, listeners and delegation.
        // Framework overloads may call each other, so route them through a per-attempt model.
        class Turn implements ChatModel {
            private final Operation selected;
            private final Instant timestamp = Instant.now();
            private final long startNanos = System.nanoTime();
            private Call call;
            private Runnable finish;

            Turn(Operation selected) {
                this.selected = selected;
            }

            private void start(
                    String provider, String name, String profile, Supplier<Payload> input) {
                try {
                    // Resolve retries against the actual model before masking its labels.
                    var invocation = run.invocations.startModel(selected, provider, name, profile);
                    var target = policy.modelTarget(provider, name, profile);
                    call = new Call(invocation, origin, target, null, startNanos);
                    record(invocation, origin, target, MODEL_REQUEST, input, timestamp, null);
                } catch (RuntimeException | Error failure) {
                    run.invalidate();
                    throw failure;
                }
            }

            private void request(String name, boolean effective, Supplier<ChatRequest> source) {
                start(
                        delegate.provider().name(),
                        name,
                        effective ? "effective-v1" : null,
                        () -> payloads.request(source.get(), effective));
            }

            <T> T execute(Function<ChatModel, T> action) {
                T result;
                try {
                    result = action.apply(this);
                } catch (RuntimeException | Error failure) {
                    try {
                        if (run.phase == Phase.BUSY) {
                            // No effective request exists if construction or merging failed.
                            if (call == null) start(null, null, null, () -> ChatPayloads.WITHHELD);
                            call.complete(
                                    MODEL_ERROR,
                                    () -> ChatPayloads.failure(failure.getClass().getSimpleName()));
                        }
                    } catch (RuntimeException | Error captureFailure) {
                        run.invalidate();
                        if (captureFailure != failure) failure.addSuppressed(captureFailure);
                    }
                    throw failure;
                }
                if (run.phase == Phase.BUSY) finish.run();
                return result;
            }

            // Keep the full response even if the inherited chat(String) returns only its text.
            // Complete the attempt after the outer overload and its listeners have returned.
            private ChatResponse answered(ChatResponse response) {
                finish = () -> call.response(response);
                return response;
            }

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
                request(
                        null,
                        false,
                        () -> ChatRequest.builder().messages(UserMessage.from(prompt)).build());
                String text = delegate.chat(prompt);
                finish = () -> call.textResponse(text);
                return text;
            }

            @Override
            public ChatResponse chat(ChatMessage... messages) {
                if (standard(ChatMessage[].class)) return ChatModel.super.chat(messages);
                request(null, false, () -> ChatRequest.builder().messages(messages).build());
                return answered(delegate.chat(messages));
            }

            @Override
            public ChatResponse chat(List<ChatMessage> messages) {
                if (standard(List.class)) return ChatModel.super.chat(messages);
                request(null, false, () -> ChatRequest.builder().messages(messages).build());
                return answered(delegate.chat(messages));
            }

            @Override
            public ChatResponse chat(ChatRequest request) {
                if (standard(ChatRequest.class)) return ChatModel.super.chat(request);
                request(request.modelName(), false, () -> request);
                return answered(delegate.chat(request));
            }

            @Override
            public ChatResponse chat(ChatRequest request, ChatRequestOptions options) {
                if (standard(ChatRequest.class, ChatRequestOptions.class))
                    return ChatModel.super.chat(request, options);
                request(request.modelName(), false, () -> request);
                return answered(delegate.chat(request, options));
            }

            @Override
            public ChatResponse doChat(ChatRequest request) {
                request(request.modelName(), true, () -> request);
                return answered(delegate.doChat(request));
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
        }

        return new SynchronousChatModel() {
            @Override
            <T> T observe(Function<ChatModel, T> action) {
                return runBoundary(
                        () -> {
                            run.requireResultsRead();
                            return new Turn(operation.get()).execute(action);
                        });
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
        if (bindings != null && origin != bindings.tool())
            throw new IllegalArgumentException("Unexpected tool strategy");
        Objects.requireNonNull(delegate);
        Objects.requireNonNull(origin);
        Objects.requireNonNull(operation);
        return new ToolExecutor() {
            @Override
            public String execute(ToolExecutionRequest request, Object memoryId) {
                return invokeTool(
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
                return invokeTool(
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
        run.checkThread();
        return List.copyOf(run.events);
    }

    @Override
    public List<ExecutionEvent> finish() {
        run.finish();
        return events();
    }

    private void requireComplete() {
        run.checkOpen();
        run.requireResultsRead();
    }

    /** Explicitly publish a completed execution, which can include handled failures. */
    public Recording save(
            Path root, String recordingId, Outcome outcome, RecordingStore.Storage storage) {
        if (bindings != null) throw new IllegalStateException("Managed scenarios own publication");
        requireComplete();
        var recording =
                new RecordingStore(root, scenarioId, policy)
                        .record(recordingId, executionId, outcome, events(), storage);
        run.finish();
        return recording;
    }

    // A captured delegate failure completes its call. Any other interruption invalidates the run.
    private <T> T runBoundary(Supplier<T> action) {
        run.begin();
        try {
            return action.get();
        } finally {
            if (run.phase == Phase.BUSY) run.invalidate();
        }
    }

    private <T> T invokeTool(
            Supplier<Operation> operation,
            Provenance origin,
            Tool target,
            ToolExecutionRequest tool,
            Supplier<Payload> input,
            Supplier<T> delegate,
            BiFunction<Call, T, T> finish) {
        return runBoundary(
                () -> {
                    var invocation = run.invocations.startTool(operation.get(), tool);
                    record(invocation, origin, target, TOOL_CALL, input, Instant.now(), null);
                    var call = new Call(invocation, origin, target, tool.id(), System.nanoTime());
                    var result = call.execute(delegate, ChatPayloads.ToolFailureStage.EXECUTION);
                    return run.phase == Phase.INVALID ? result : finish.apply(call, result);
                });
    }

    /** The call remains open until the application actually reads a lazy tool result. */
    private final class Call {
        private final Invocation invocation;
        private final Provenance origin;
        private final Target target;
        private final String toolId;
        private final long start;

        Call(Invocation invocation, Provenance origin, Target target, String toolId, long start) {
            this.start = start;
            this.invocation = invocation;
            this.origin = origin;
            this.target = target;
            this.toolId = toolId;
        }

        private <T> T execute(Supplier<T> action, ChatPayloads.ToolFailureStage stage) {
            try {
                return action.get();
            } catch (RuntimeException | Error failure) {
                try {
                    complete(
                            TOOL_ERROR,
                            () ->
                                    ChatPayloads.toolFailure(
                                            failure.getClass().getSimpleName(), stage));
                } catch (RuntimeException captureFailure) {
                    failure.addSuppressed(captureFailure);
                }
                throw failure;
            }
        }

        private void complete(Kind kind, Supplier<Payload> source) {
            if (run.phase == Phase.INVALID) return;
            record(
                    invocation,
                    origin,
                    target,
                    kind,
                    source,
                    Instant.now(),
                    Duration.ofNanos(System.nanoTime() - start));
            if (kind == TOOL_RESULT) run.invocations.consumed(toolId);
            run.pending.remove(invocation);
            if (run.phase == Phase.BUSY) run.phase = Phase.OPEN;
        }

        private void response(ChatResponse response) {
            if (response.aiMessage().hasToolExecutionRequests())
                run.invocations.response(invocation, response.aiMessage().toolExecutionRequests());
            complete(MODEL_RESPONSE, () -> payloads.response(response));
        }

        private void textResponse(String text) {
            complete(MODEL_RESPONSE, () -> ChatPayloads.textResponse(text));
        }

        private String toolText(String text) {
            complete(TOOL_RESULT, () -> ChatPayloads.result(text));
            return text;
        }

        private ToolExecutionResult toolResult(ToolExecutionResult result) {
            if (result.isError()) {
                complete(TOOL_ERROR, ChatPayloads::reportedError);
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
                    if (run.phase == Phase.BUSY) {
                        run.pending.add(invocation);
                        run.phase = Phase.OPEN;
                    }
                    return wrapped;
                }
                complete(TOOL_RESULT, () -> ChatPayloads.result(eager.resultContents()));
            }
            return result;
        }

        private String readLazy(ToolExecutionResult original) {
            run.checkThread();
            if (!run.pending.contains(invocation)) return lazyText(original);
            return runBoundary(
                    () ->
                            toolText(
                                    execute(
                                            () -> lazyText(original),
                                            ChatPayloads.ToolFailureStage.RESULT_READ)));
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
            Instant timestamp,
            Duration duration) {
        int sequence = run.events.size();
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
        var approved = policy.capture(event);
        if (kind == MODEL_REQUEST && recordedTools != null) recordedTools.bindLiveModel(approved);
        run.events.add(approved);
        if (kind != MODEL_REQUEST && kind != TOOL_CALL)
            run.invocations.complete(invocation, kind == MODEL_ERROR || kind == TOOL_ERROR);
    }
}
