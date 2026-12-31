package example.assistant;

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.tool.ToolExecutionErrorHandler;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.langchain4j.service.tool.ToolProviderResult;

/** The caller supplies tools already scoped to the current account. */
public interface AccountAssistant {
    String answer(String question);

    static AccountAssistant create(ChatModel model, ToolExecutor executor, String... toolNames) {
        var tools = ToolProviderResult.builder();
        for (var name : toolNames) {
            tools.add(ToolSpecification.builder().name(name).build(), executor);
        }
        var registry = tools.build();
        return AiServices.builder(AccountAssistant.class)
                .chatModel(model)
                .toolProvider(request -> registry)
                .toolExecutionErrorHandler(ToolExecutionErrorHandler.failInvocation())
                .maxToolCallingRoundTrips(2)
                .build();
    }
}
