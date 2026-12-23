package dev.spancase.langchain4j;

import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static dev.spancase.core.event.ExecutionEvent.Provenance.RECORDED;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.*;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.tool.*;
import dev.spancase.core.event.*;
import dev.spancase.core.event.ExecutionEvent.*;
import dev.spancase.core.recording.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;

/** One sequential offline execution. No live model or tool delegate is accepted. */
public final class LangChain4jReplay {
    private final ReplaySession session;
    private final ReplayPayloads answers;
    private final String executionId;
    private final Thread owner = Thread.currentThread();
    private final Invocations invocations = new Invocations();
    private final ChatPayloads comparison = ChatPayloads.comparison();
    private final List<ExecutionEvent> events = new ArrayList<>();

    private enum State {
        OPEN,
        BUSY,
        INVALID,
        FINISHED
    }

    private State state = State.OPEN;

    public LangChain4jReplay(RecordingStore store, String recordingId, String executionId) {
        this(store, recordingId, executionId, RequestMatcher.DriftPolicy.WARN, Normalization.NONE);
    }

    public LangChain4jReplay(
            RecordingStore store,
            String recordingId,
            String executionId,
            RequestMatcher.DriftPolicy drift,
            Normalization normalization) {
        this.executionId = Objects.requireNonNull(executionId);
        session = store.replay(recordingId, drift, normalization);
        answers = new ReplayPayloads(session.recording());
    }

    public ChatModel model(Supplier<Operation> operation) {
        return model(ModelProvider.OTHER, DefaultChatRequestParameters.EMPTY, operation);
    }

    /** Specify the provider and defaults to compare against without constructing a live client. */
    public ChatModel model(
            ModelProvider provider, ChatRequestParameters defaults, Supplier<Operation> operation) {
        Objects.requireNonNull(provider);
        Objects.requireNonNull(defaults);
        Objects.requireNonNull(operation);
        return new ChatModel() {
            @Override
            public ModelProvider provider() {
                return provider;
            }

            @Override
            public ChatRequestParameters defaultRequestParameters() {
                return defaults;
            }

            @Override
            public ChatResponse doChat(ChatRequest request) {
                var outcome =
                        boundary(
                                () -> {
                                    var id =
                                            invocations.startModel(
                                                    operation.get(),
                                                    provider.name(),
                                                    request.modelName(),
                                                    "effective-v1");
                                    var target =
                                            session.policy()
                                                    .modelTarget(
                                                            provider.name(),
                                                            request.modelName(),
                                                            "effective-v1");
                                    Payload payload;
                                    try {
                                        payload = comparison.request(request, true);
                                    } catch (RuntimeException unsupported) {
                                        payload = ChatPayloads.WITHHELD;
                                    }
                                    var result = step(id, target, MODEL_REQUEST, payload);
                                    if (result.kind() == MODEL_RESPONSE) {
                                        var ai = answers.model(result.sequence()).aiMessage();
                                        if (ai.hasToolExecutionRequests())
                                            invocations.response(id, ai.toolExecutionRequests());
                                    }
                                    return result;
                                });
                // Propagate a recorded failure only after completing this attempt. The caller
                // may then enter the next explicit retry, just as in the original execution.
                answers.throwIfFailure(outcome.sequence());
                return answers.model(outcome.sequence());
            }
        };
    }

    public ToolExecutor tool(Supplier<Operation> operation) {
        Objects.requireNonNull(operation);
        return new ToolExecutor() {
            private long result(ToolExecutionRequest request) {
                var outcome =
                        boundary(
                                () -> {
                                    var id = invocations.replayTool(operation.get(), request);
                                    return step(
                                            id,
                                            new Tool(request.name()),
                                            TOOL_CALL,
                                            ChatPayloads.arguments(request));
                                });
                answers.throwIfFailure(outcome.sequence());
                return outcome.sequence();
            }

            @Override
            public String execute(ToolExecutionRequest request, Object memoryId) {
                long sequence = result(request);
                if (answers.reportedError(sequence))
                    throw new IllegalStateException("ToolReportedError");
                return answers.tool(sequence);
            }

            @Override
            public ToolExecutionResult executeWithContext(
                    ToolExecutionRequest request, InvocationContext context) {
                long sequence = result(request);
                String text = answers.tool(sequence);
                var result = ToolExecutionResult.builder().isError(answers.reportedError(sequence));
                return text == null
                        ? result.resultTextSupplier(() -> null).build()
                        : result.resultText(text).build();
            }
        };
    }

    private ExecutionEvent step(Invocation id, Target target, Kind kind, Payload payload) {
        if (state != State.BUSY) throw new IllegalStateException("Replay interrupted");
        var request = event(id, target, kind, payload);
        var approved = session.policy().capture(request);
        var outcome = session.next(request);
        events.add(approved);
        events.add(session.policy().capture(event(id, target, outcome.kind(), outcome.payload())));
        invocations.complete(id, outcome.outcome() == Outcome.FAILED);
        return outcome;
    }

    private ExecutionEvent event(Invocation id, Target target, Kind kind, Payload payload) {
        int sequence = events.size();
        return new ExecutionEvent(
                session.recording().scenarioId(),
                executionId,
                "e" + sequence,
                sequence,
                id,
                kind,
                RECORDED,
                target,
                Instant.now(),
                null,
                null,
                payload);
    }

    private ExecutionEvent boundary(Supplier<ExecutionEvent> action) {
        checkOpen();
        state = State.BUSY;
        try {
            var result = action.get();
            state = State.OPEN;
            return result;
        } finally {
            if (state != State.OPEN) {
                invocations.close();
                state = State.INVALID;
            }
        }
    }

    private void checkOpen() {
        if (Thread.currentThread() != owner)
            throw new IllegalStateException("Replay belongs to another thread");
        if (state == State.BUSY) state = State.INVALID;
        if (state != State.OPEN)
            throw new IllegalStateException("Replay is busy, invalid or finished");
    }

    public List<ExecutionEvent> events() {
        return List.copyOf(events);
    }

    public List<RequestMatcher.Diagnostic> warnings() {
        return session.warnings();
    }

    public List<RequestMatcher.Diagnostic> unconsumed() {
        return session.unconsumed();
    }

    /** End the run and fail if it skipped any recorded interaction or retry. */
    public void verifyComplete() {
        checkOpen();
        state = State.FINISHED;
        invocations.close();
        session.verifyComplete();
    }
}
