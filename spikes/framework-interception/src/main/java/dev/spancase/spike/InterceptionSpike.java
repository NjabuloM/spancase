package dev.spancase.spike;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.service.tool.ToolProvider;
import dev.langchain4j.service.tool.ToolProviderResult;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public final class InterceptionSpike {

    public static void main(String[] args) {
        langChain4jModelAndToolReplay();
        springAiModelAndToolBoundaries();
        System.out.println("Spike passed: model responses and tool results replayed offline.");
    }

    private static void langChain4jModelAndToolReplay() {
        var liveToolCalls = new AtomicInteger();
        var recorded = new Exchanges();
        var liveModel = new RecordingLangChainModel(new ScriptedLangChainModel(), recorded, false);
        var liveAssistant = langChainAssistant(liveModel, new ToolLedger(false, recorded, liveToolCalls));

        String liveAnswer = liveAssistant.answer("Find customer 42");
        require("Customer 42".equals(liveAnswer), "LangChain4j live run returned unexpected answer");
        require(liveToolCalls.get() == 1, "LangChain4j live tool was not executed once");
        require(recorded.langChainExchanges.size() == 2, "Expected two LangChain4j model exchanges");

        var replayModel = new RecordingLangChainModel(new ScriptedLangChainModel(), recorded, true);
        var replayAssistant = langChainAssistant(replayModel, new ToolLedger(true, recorded, liveToolCalls));
        String replayAnswer = replayAssistant.answer("Find customer 42");

        require(liveAnswer.equals(replayAnswer), "LangChain4j replay changed the result");
        require(liveToolCalls.get() == 1, "LangChain4j replay invoked the real tool");
        var recordedToolRequest = recorded.langChainExchanges.getFirst().response.aiMessage().toolExecutionRequests().getFirst();
        require("provider-call-7".equals(recordedToolRequest.id()), "Recorded LangChain4j tool-call ID changed");
        System.out.println("LangChain4j: intercepted ChatModel.doChat and ToolExecutor; replay preserved tool-call ID "
                + recordedToolRequest.id());
    }

    private static LookupAssistant langChainAssistant(ChatModel model, ToolLedger ledger) {
        ToolSpecification specification = ToolSpecification.builder()
                .name("lookup_customer")
                .description("Look up a customer by ID")
                .parameters(JsonObjectSchema.builder().addStringProperty("customerId").required("customerId").build())
                .build();
        ToolExecutor executor = (request, memoryId) -> ledger.execute(
                request.id(), request.name(), request.arguments(),
                () -> "Customer " + customerId(request.arguments()));
        ToolProvider provider = request -> ToolProviderResult.builder().add(specification, executor).build();
        return AiServices.builder(LookupAssistant.class)
                .chatModel(model)
                .toolProvider(provider)
                .build();
    }

    private static String customerId(String json) {
        return json.replaceAll(".*\\\"customerId\\\"\\s*:\\s*\\\"([^\\\"]+)\\\".*", "$1");
    }

    private static void springAiModelAndToolBoundaries() {
        var modelExchanges = new Exchanges();
        var delegateCalls = new AtomicInteger();
        org.springframework.ai.chat.model.ChatModel delegate = prompt -> {
            delegateCalls.incrementAndGet();
            var toolCall = new AssistantMessage.ToolCall(
                    "spring-call-9", "function", "lookup_customer", "{\"customerId\":\"42\"}");
            var assistant = AssistantMessage.builder().toolCalls(List.of(toolCall)).build();
            return new org.springframework.ai.chat.model.ChatResponse(List.of(new Generation(assistant)));
        };
        var liveModel = new RecordingSpringModel(delegate, modelExchanges, false);
        org.springframework.ai.chat.model.ChatResponse liveResponse = liveModel.call(new Prompt("Find customer 42"));

        var liveToolCalls = new AtomicInteger();
        ToolDefinition definition = ToolDefinition.builder()
                .name("lookup_customer")
                .description("Look up a customer by ID")
                .inputSchema("{\"type\":\"object\",\"properties\":{\"customerId\":{\"type\":\"string\"}}}")
                .build();
        var toolLedger = new SpringToolLedger();
        var liveToolCall = liveResponse.getResult().getOutput().getToolCalls().getFirst();
        ToolCallback liveCallback = new CountingToolCallback(definition, liveToolCalls);
        String liveResult = toolLedger.executeLive(liveToolCall, liveCallback);
        require("Customer 42".equals(liveResult), "Spring AI live tool returned unexpected result");
        require(liveToolCalls.get() == 1, "Spring AI live callback was not invoked once");

        var replayModel = new RecordingSpringModel(delegate, modelExchanges, true);
        org.springframework.ai.chat.model.ChatResponse replayResponse = replayModel.call(new Prompt("Find customer 42"));
        var replayToolCall = replayResponse.getResult().getOutput().getToolCalls().getFirst();
        String replayResult = toolLedger.executeRecorded(replayToolCall);
        require(liveResult.equals(replayResult), "Spring AI replay changed the tool result");
        require(delegateCalls.get() == 1, "Spring AI replay called the live model");
        require("spring-call-9".equals(replayResponse.getResult().getOutput().getToolCalls().getFirst().id()),
                "Spring AI replay changed the recorded tool-call ID");
        System.out.println("Spring AI: intercepted ChatModel.call and ToolCallback; replay preserved tool-call ID spring-call-9");
    }

    private interface LookupAssistant {
        String answer(String question);
    }

    private record ModelExchange(ChatRequest request, ChatResponse response) { }

    private static final class Exchanges {
        private final List<ModelExchange> langChainExchanges = new ArrayList<>();
        private final List<SpringExchange> springExchanges = new ArrayList<>();
        private final List<ToolExchange> toolExchanges = new ArrayList<>();
    }

    private record SpringExchange(Prompt request, org.springframework.ai.chat.model.ChatResponse response) { }
    private record ToolExchange(String id, String name, String arguments, String result) { }
    private record SpringToolExchange(String id, String name, String arguments, String result) { }

    private static final class ScriptedLangChainModel implements ChatModel {
        private boolean requestedTool;

        @Override
        public ChatResponse doChat(ChatRequest request) {
            if (!requestedTool) {
                requestedTool = true;
                ToolExecutionRequest toolRequest = ToolExecutionRequest.builder()
                        .id("provider-call-7")
                        .name("lookup_customer")
                        .arguments("{\"customerId\":\"42\"}")
                        .build();
                return ChatResponse.builder().aiMessage(AiMessage.from(toolRequest)).build();
            }
            return ChatResponse.builder().aiMessage(AiMessage.from("Customer 42")).build();
        }
    }

    private static final class RecordingLangChainModel implements ChatModel {
        private final ChatModel delegate;
        private final Exchanges exchanges;
        private final boolean replay;
        private int cursor;

        private RecordingLangChainModel(ChatModel delegate, Exchanges exchanges, boolean replay) {
            this.delegate = delegate;
            this.exchanges = exchanges;
            this.replay = replay;
        }

        @Override
        public ChatResponse doChat(ChatRequest request) {
            if (replay) {
                return exchanges.langChainExchanges.get(cursor++).response();
            }
            ChatResponse response = delegate.chat(request);
            exchanges.langChainExchanges.add(new ModelExchange(request, response));
            return response;
        }
    }

    private static final class ToolLedger {
        private final boolean replay;
        private final Exchanges exchanges;
        private final AtomicInteger liveToolCalls;
        private int cursor;

        private ToolLedger(boolean replay, Exchanges exchanges, AtomicInteger liveToolCalls) {
            this.replay = replay;
            this.exchanges = exchanges;
            this.liveToolCalls = liveToolCalls;
        }

        private String execute(String id, String name, String arguments, java.util.function.Supplier<String> live) {
            if (replay) {
                ToolExchange recorded = exchanges.toolExchanges.get(cursor++);
                require(recorded.name().equals(name), "Tool replay name mismatch");
                require(recorded.arguments().equals(arguments), "Tool replay arguments mismatch");
                return recorded.result();
            }
            liveToolCalls.incrementAndGet();
            String result = live.get();
            exchanges.toolExchanges.add(new ToolExchange(id, name, arguments, result));
            return result;
        }
    }

    private static final class RecordingSpringModel implements org.springframework.ai.chat.model.ChatModel {
        private final org.springframework.ai.chat.model.ChatModel delegate;
        private final Exchanges exchanges;
        private final boolean replay;
        private int cursor;

        private RecordingSpringModel(org.springframework.ai.chat.model.ChatModel delegate, Exchanges exchanges, boolean replay) {
            this.delegate = delegate;
            this.exchanges = exchanges;
            this.replay = replay;
        }

        @Override
        public org.springframework.ai.chat.model.ChatResponse call(Prompt prompt) {
            if (replay) {
                return exchanges.springExchanges.get(cursor++).response();
            }
            org.springframework.ai.chat.model.ChatResponse response = delegate.call(prompt);
            exchanges.springExchanges.add(new SpringExchange(prompt, response));
            return response;
        }
    }

    private static final class SpringToolLedger {
        private SpringToolExchange recorded;

        private String executeLive(AssistantMessage.ToolCall call, ToolCallback callback) {
            String result = callback.call(call.arguments());
            recorded = new SpringToolExchange(call.id(), call.name(), call.arguments(), result);
            return result;
        }

        private String executeRecorded(AssistantMessage.ToolCall call) {
            require(recorded != null, "Spring AI tool has no recording");
            require(recorded.id().equals(call.id()), "Spring AI replay tool-call ID mismatch");
            require(recorded.name().equals(call.name()), "Spring AI replay tool name mismatch");
            require(recorded.arguments().equals(call.arguments()), "Spring AI replay tool arguments mismatch");
            return recorded.result();
        }
    }

    private static final class CountingToolCallback implements ToolCallback {
        private final ToolDefinition definition;
        private final AtomicInteger count;

        private CountingToolCallback(ToolDefinition definition, AtomicInteger count) {
            this.definition = definition;
            this.count = count;
        }

        @Override
        public ToolDefinition getToolDefinition() {
            return definition;
        }

        @Override
        public String call(String arguments) {
            count.incrementAndGet();
            return "Customer " + customerId(arguments);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
