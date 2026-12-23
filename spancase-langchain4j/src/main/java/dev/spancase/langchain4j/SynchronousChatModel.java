package dev.spancase.langchain4j;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.ChatRequestOptions;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.util.List;
import java.util.function.Function;

/** Wrap the outer call once, before LangChain4j constructs a request or merges defaults. */
abstract class SynchronousChatModel implements ChatModel {
    abstract <T> T observe(Function<ChatModel, T> action);

    @Override
    public final String chat(String prompt) {
        return observe(turn -> turn.chat(prompt));
    }

    @Override
    public final ChatResponse chat(ChatMessage... messages) {
        return observe(turn -> turn.chat(messages));
    }

    @Override
    public final ChatResponse chat(List<ChatMessage> messages) {
        return observe(turn -> turn.chat(messages));
    }

    @Override
    public final ChatResponse chat(ChatRequest request) {
        return observe(turn -> turn.chat(request));
    }

    @Override
    public final ChatResponse chat(ChatRequest request, ChatRequestOptions options) {
        return observe(turn -> turn.chat(request, options));
    }

    @Override
    public final ChatResponse doChat(ChatRequest request) {
        return observe(turn -> turn.doChat(request));
    }
}
