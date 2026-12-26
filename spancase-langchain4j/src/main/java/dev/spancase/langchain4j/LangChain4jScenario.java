package dev.spancase.langchain4j;

import static dev.spancase.core.recording.StrategyException.Code.*;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.invocation.InvocationContext;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.service.tool.*;
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.ExecutionEvent.Provenance;
import dev.spancase.core.recording.*;
import dev.spancase.core.recording.InteractionPlan.*;
import java.util.*;
import java.util.function.Supplier;

/** One sequential execution with the delegates validated before either boundary can run. */
public final class LangChain4jScenario implements ScenarioRun {
    private final RunState run = new RunState();
    private final InteractionPlan plan;
    private final ChatModel model;
    private final ToolExecutor tool;
    private final LangChain4jCapture capture;
    private final LangChain4jReplay replay;

    public static Builder builder(Execution execution) {
        return new Builder(execution);
    }

    public static final class Builder {
        private final Execution execution;
        private ChatModel model;
        private ToolExecutor tool;

        private Builder(Execution execution) {
            this.execution = Objects.requireNonNull(execution);
        }

        public Builder liveModel(ChatModel delegate) {
            if (execution.plan().model() != Model.LIVE || model != null || delegate == null)
                throw new StrategyException(MODEL_BINDING_MISMATCH);
            model = delegate;
            return this;
        }

        public Builder liveTool(ToolExecutor delegate) {
            return bind(Tool.LIVE, delegate);
        }

        public Builder stubbedTool(ToolExecutor delegate) {
            return bind(Tool.STUBBED, delegate);
        }

        private Builder bind(Tool source, ToolExecutor delegate) {
            if (source != execution.plan().tool() || tool != null || delegate == null)
                throw new StrategyException(TOOL_BINDING_MISMATCH);
            tool = delegate;
            return this;
        }

        public LangChain4jScenario build() {
            var plan = execution.plan();
            if (plan.model() == Model.LIVE && model == null)
                throw new StrategyException(MODEL_BINDING_MISMATCH);
            if ((plan.tool() == Tool.LIVE || plan.tool() == Tool.STUBBED) && tool == null)
                throw new StrategyException(TOOL_BINDING_MISMATCH);
            execution.claim();
            return new LangChain4jScenario(this);
        }
    }

    private LangChain4jScenario(Builder builder) {
        var execution = builder.execution;
        plan = execution.plan();
        model = builder.model;
        tool = builder.tool;
        capture = new LangChain4jCapture(execution, run);
        replay =
                execution
                        .replay()
                        .map(
                                session ->
                                        new LangChain4jReplay(
                                                session, execution.executionId(), run))
                        .orElse(null);
    }

    public ChatModel model(Supplier<Operation> operation) {
        return switch (plan.model()) {
            case LIVE -> capture.model(model, Provenance.LIVE, operation);
            case RECORDED -> replay.model(operation);
        };
    }

    /** Compare a recorded model with the expected provider and defaults without a live client. */
    public ChatModel model(
            ModelProvider provider, ChatRequestParameters defaults, Supplier<Operation> operation) {
        if (plan.model() != Model.RECORDED) throw new StrategyException(MODEL_BINDING_MISMATCH);
        return replay.model(provider, defaults, operation);
    }

    public ToolExecutor tool(Supplier<Operation> operation) {
        return switch (plan.tool()) {
            case LIVE -> capture.tool(tool, Provenance.LIVE, operation);
            case STUBBED -> capture.tool(tool, Provenance.STUBBED, operation);
            case RECORDED -> replay.tool(operation);
            case DENY ->
                    new ToolExecutor() {
                        @Override
                        public String execute(ToolExecutionRequest request, Object memoryId) {
                            throw run.deny();
                        }

                        @Override
                        public ToolExecutionResult executeWithContext(
                                ToolExecutionRequest request, InvocationContext context) {
                            throw run.deny();
                        }
                    };
        };
    }

    public List<ExecutionEvent> events() {
        return List.copyOf(run.events);
    }

    public List<RequestMatcher.Diagnostic> warnings() {
        return replay == null ? List.of() : replay.warnings();
    }

    @Override
    public List<ExecutionEvent> finish() {
        return replay == null ? capture.finish() : replay.finish();
    }
}
