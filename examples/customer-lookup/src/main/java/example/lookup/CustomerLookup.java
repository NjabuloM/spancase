package example.lookup;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.ToolExecutionErrorHandler;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.service.tool.ToolProviderResult;

/** The application's only external boundaries are supplied by its caller. */
public final class CustomerLookup {
    private CustomerLookup() {}

    public interface Assistant {
        String answer(String question);
    }

    public static final String LOOKUP = "lookup_customer";

    public static String answer(String question, ChatModel model, ToolExecutor lookup) {
        var spec =
                ToolSpecification.builder()
                        .name(LOOKUP)
                        .description("Look up a customer name by ID")
                        .parameters(
                                JsonObjectSchema.builder()
                                        .addStringProperty("customerId")
                                        .required("customerId")
                                        .build())
                        .build();
        var tools = ToolProviderResult.builder().add(spec, lookup).build();
        return AiServices.builder(Assistant.class)
                .chatModel(model)
                .toolProvider(request -> tools)
                .toolExecutionErrorHandler(ToolExecutionErrorHandler.failInvocation())
                .maxToolCallingRoundTrips(2)
                .build()
                .answer(question);
    }
}
