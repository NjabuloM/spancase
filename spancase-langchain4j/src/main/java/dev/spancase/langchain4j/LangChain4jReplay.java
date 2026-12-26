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
import java.util.function.*;

/** One sequential offline execution. No live model or tool delegate is accepted. */
public final class LangChain4jReplay implements ScenarioRun {
    // Setup failures have no effective model target. Redacted targets retain a withheld flag.
    private static final Model SETUP_TARGET = new Model(null, null);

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
    private int pendingReads;

    public LangChain4jReplay(RecordingStore store, String recordingId, String executionId) {
        this(store, recordingId, executionId, RequestMatcher.DriftPolicy.WARN, Normalization.NONE);
    }

    public LangChain4jReplay(
            RecordingStore store,
            String recordingId,
            String executionId,
            RequestMatcher.DriftPolicy drift,
            Normalization normalization) {
        this(store.replay(recordingId, drift, normalization), executionId);
    }

    public LangChain4jReplay(ReplaySession session, String executionId) {
        this.executionId = Objects.requireNonNull(executionId);
        this.session = Objects.requireNonNull(session);
        answers = new ReplayPayloads(session.recording());
    }

    @Override
    public List<ExecutionEvent> finish() {
        verifyComplete();
        return events();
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
        // Only this per-attempt model uses ChatModel's inherited overloads. Their calls to
        // each other, including the merge before doChat, belong to one logical invocation.
        class Turn implements ChatModel {
            private final Operation selected;
            private boolean entered;
            private RuntimeException replayed;

            Turn(Operation selected) {
                this.selected = selected;
            }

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
                entered = true;
                var id =
                        invocations.startModel(
                                selected, provider.name(), request.modelName(), "effective-v1");
                var target =
                        session.policy()
                                .modelTarget(provider.name(), request.modelName(), "effective-v1");
                Payload payload;
                try {
                    payload = comparison.request(request, true);
                } catch (RuntimeException unsupported) {
                    payload = ChatPayloads.WITHHELD;
                }
                var result =
                        begin(
                                id,
                                target,
                                MODEL_REQUEST,
                                payload,
                                outcome -> validateSetup(outcome, null));
                complete(id, target, result);
                if (result.kind() == MODEL_ERROR) {
                    replayed = answers.exception(result.sequence());
                    throw replayed;
                }
                var response = answers.model(result.sequence());
                var ai = response.aiMessage();
                if (ai.hasToolExecutionRequests())
                    invocations.response(id, ai.toolExecutionRequests());
                return response;
            }

            <T> T execute(Function<ChatModel, T> action) {
                try {
                    return action.apply(this);
                } catch (RuntimeException | Error failure) {
                    if (!entered && state == State.BUSY) {
                        try {
                            matchSetupFailure(selected, failure);
                        } catch (RuntimeException mismatch) {
                            // Preserve the caller's original setup exception, but a caught
                            // mismatch can never turn this execution into a passing replay.
                            failure.addSuppressed(mismatch);
                            throw failure;
                        }
                    } else if (failure != replayed) {
                        throw failure;
                    }
                    // A matched failure permits the application's explicit retry.
                    state = State.OPEN;
                    throw failure;
                }
            }
        }

        return new SynchronousChatModel() {
            @Override
            public ModelProvider provider() {
                return provider;
            }

            @Override
            public ChatRequestParameters defaultRequestParameters() {
                return defaults;
            }

            @Override
            <T> T observe(Function<ChatModel, T> action) {
                return boundary(
                        () -> {
                            requireResultsRead();
                            return new Turn(operation.get()).execute(action);
                        });
            }
        };
    }

    private void matchSetupFailure(Operation operation, Throwable failure) {
        var id = invocations.startModel(operation, null, null, null);
        var result =
                begin(
                        id,
                        SETUP_TARGET,
                        MODEL_REQUEST,
                        ChatPayloads.WITHHELD,
                        outcome -> validateSetup(outcome, failure.getClass()));
        complete(id, SETUP_TARGET, result);
    }

    private void validateSetup(ExecutionEvent outcome, Class<? extends Throwable> localFailure) {
        var recordedFailure =
                outcome.kind() == MODEL_ERROR && SETUP_TARGET.equals(outcome.target())
                        ? answers.exception(outcome.sequence()).getClass()
                        : null;
        if (recordedFailure != localFailure)
            throw new IllegalStateException(
                    "REPLAY_MODEL_SETUP_MISMATCH sequence=" + outcome.sequence());
    }

    private record ToolAttempt(Invocation id, Tool target, ExecutionEvent outcome) {}

    public ToolExecutor tool(Supplier<Operation> operation) {
        Objects.requireNonNull(operation);
        return new ToolExecutor() {
            private ToolAttempt result(ToolExecutionRequest request, boolean context) {
                var attempt = boundary(() -> startTool(operation.get(), request, context));
                var outcome = attempt.outcome();
                if (outcome.kind() == TOOL_ERROR && !answers.failsOnRead(outcome.sequence()))
                    throw answers.exception(outcome.sequence());
                return attempt;
            }

            @Override
            public String execute(ToolExecutionRequest request, Object memoryId) {
                return answers.tool(result(request, false).outcome().sequence());
            }

            @Override
            public ToolExecutionResult executeWithContext(
                    ToolExecutionRequest request, InvocationContext context) {
                var attempt = result(request, true);
                var sequence = attempt.outcome().sequence();
                var result = ToolExecutionResult.builder();
                if (answers.failsOnRead(sequence))
                    return result.resultTextSupplier(new DeferredFailure(attempt)).build();
                String text = answers.tool(sequence);
                return text == null
                        ? result.resultTextSupplier(() -> null).build()
                        : result.resultText(text).build();
            }
        };
    }

    private ToolAttempt startTool(
            Operation operation, ToolExecutionRequest request, boolean context) {
        var id = invocations.replayTool(operation, request);
        var target = new Tool(request.name());
        var outcome =
                begin(
                        id,
                        target,
                        TOOL_CALL,
                        ChatPayloads.arguments(request),
                        result -> {
                            if (!context && answers.failsOnRead(result.sequence()))
                                throw new IllegalStateException(
                                        "REPLAY_RESULT_READ_REQUIRES_CONTEXT sequence="
                                                + result.sequence());
                        });
        if (answers.failsOnRead(outcome.sequence())) pendingReads++;
        else complete(id, target, outcome);
        return new ToolAttempt(id, target, outcome);
    }

    private final class DeferredFailure implements Supplier<String> {
        private final ToolAttempt attempt;
        private boolean observed;

        DeferredFailure(ToolAttempt attempt) {
            this.attempt = attempt;
        }

        @Override
        public String get() {
            if (!observed) {
                boundary(
                        () -> {
                            complete(attempt.id(), attempt.target(), attempt.outcome());
                            pendingReads--;
                            observed = true;
                            return null;
                        });
            }
            throw answers.exception(attempt.outcome().sequence());
        }
    }

    private void requireResultsRead() {
        if (pendingReads != 0)
            throw new IllegalStateException("Recorded tool results are still pending");
    }

    private ExecutionEvent begin(
            Invocation id,
            Target target,
            Kind kind,
            Payload payload,
            Consumer<ExecutionEvent> validate) {
        if (state != State.BUSY) throw new IllegalStateException("Replay interrupted");
        var request = event(id, target, kind, payload);
        var approved = session.policy().capture(request);
        var outcome = session.next(request, validate);
        events.add(approved);
        return outcome;
    }

    private void complete(Invocation id, Target target, ExecutionEvent outcome) {
        events.add(session.policy().capture(event(id, target, outcome.kind(), outcome.payload())));
        invocations.complete(id, outcome.outcome() == Outcome.FAILED);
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

    private <T> T boundary(Supplier<T> action) {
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
        requireResultsRead();
        session.verifyComplete();
    }
}
