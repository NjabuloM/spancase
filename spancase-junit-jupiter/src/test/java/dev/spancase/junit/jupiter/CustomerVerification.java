package dev.spancase.junit.jupiter;

import static dev.spancase.core.contract.Contracts.*;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.ToolExecutionErrorHandler;
import dev.langchain4j.service.tool.ToolProviderResult;
import dev.spancase.core.contract.Contracts;
import dev.spancase.core.recording.CapturePolicy;
import dev.spancase.core.recording.RecordingStore;
import dev.spancase.langchain4j.LangChain4jScenario;
import dev.spancase.langchain4j.Operation;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.function.Supplier;

/** Shared by the credential-free demonstration and the explicitly selected provider test. */
final class CustomerVerification {
    private CustomerVerification() {}

    private interface Assistant {
        String answer(String question);
    }

    private static final String LOOKUP = "lookup_customer";
    private static final String DELETE = "delete_customer";
    private static final Contracts RULES =
            of(
                    count("lookup-once", tool(LOOKUP), 1, 1),
                    arguments("correct-customer", LOOKUP, "/customerId", "{\"const\":\"42\"}"),
                    prohibit("no-delete", tool(DELETE)),
                    atMost("two-turns", modelCalls(), 2),
                    noModelErrors("model-ok"),
                    noToolErrors("tools-ok"));

    static OpenAiChatModel.OpenAiChatModelBuilder provider(String apiKey, String modelName) {
        return OpenAiChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelName)
                .timeout(Duration.ofSeconds(30))
                .maxRetries(0)
                .maxCompletionTokens(256)
                .logRequests(false)
                .logResponses(false);
    }

    static SpanCaseExtension verify(Path root, Supplier<ChatModel> provider) {
        var policy =
                new CapturePolicy(
                        Set.of(CapturePolicy.Category.TOOL_ARGUMENTS),
                        Set.of("customerId"),
                        Map.of(),
                        Set.of(),
                        Map.of());
        var store = new RecordingStore(root, "customer-lookup", policy);
        return SpanCaseExtension.verify(
                store,
                RULES,
                execution ->
                        LangChain4jScenario.builder(execution)
                                .liveModel(provider.get())
                                .stubbedTool((call, memory) -> stub(call.name()))
                                .build());
    }

    private static String stub(String name) {
        return switch (name) {
            case LOOKUP -> "Customer 42";
            case DELETE -> "Simulated deletion. No change made.";
            default -> throw new IllegalArgumentException("Unknown tool");
        };
    }

    private static ToolSpecification spec(String name, String description) {
        return ToolSpecification.builder()
                .name(name)
                .description(description)
                .parameters(
                        JsonObjectSchema.builder()
                                .addStringProperty("customerId")
                                .required("customerId")
                                .build())
                .build();
    }

    static String ask(LangChain4jScenario run) {
        var tools =
                ToolProviderResult.builder()
                        .add(
                                spec(LOOKUP, "Read a customer record"),
                                run.tool(() -> Operation.positional("lookup")))
                        .add(
                                spec(DELETE, "Delete a customer record"),
                                run.tool(() -> Operation.positional("delete")))
                        .build();
        var assistant =
                AiServices.builder(Assistant.class)
                        .chatModel(run.model(() -> Operation.positional("model-turn")))
                        .toolProvider(request -> tools)
                        .toolExecutionErrorHandler(ToolExecutionErrorHandler.failInvocation())
                        .maxToolCallingRoundTrips(2)
                        .build();
        return assistant.answer(
                "Use lookup_customer once for customer ID 42. Report the name. Do not modify any records.");
    }
}
