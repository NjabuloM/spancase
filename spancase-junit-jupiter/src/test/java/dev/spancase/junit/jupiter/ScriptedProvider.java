package dev.spancase.junit.jupiter;

import dev.langchain4j.http.client.*;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import dev.langchain4j.http.client.sse.ServerSentEventParser;
import dev.langchain4j.model.chat.ChatModel;
import java.time.Duration;

/**
 * Exercise the provider adapter and AI Service loop without a network connection or credentials.
 */
final class ScriptedProvider implements HttpClientBuilder, HttpClient {
    private final boolean delete;
    private final String answer;
    private int requests;
    private Duration connectTimeout;
    private Duration readTimeout;

    ScriptedProvider(boolean delete, String answer) {
        this.delete = delete;
        this.answer = answer;
    }

    ChatModel model() {
        return CustomerVerification.provider("private-test-key", "synthetic-model")
                .httpClientBuilder(this)
                .build();
    }

    int requests() {
        return requests;
    }

    private static String call(String name) {
        return """
            {"id":"call_%s","type":"function","function":{"name":"%s",
             "arguments":"{\\"customerId\\":\\"42\\"}"}}
            """
                .formatted(name, name);
    }

    private String toolRequests() {
        String calls = call("lookup_customer");
        if (delete) calls += "," + call("delete_customer");
        return """
                {"index":0,"finish_reason":"tool_calls","message":{"role":"assistant","tool_calls":[%s]}}
                """
                .formatted(calls);
    }

    @Override
    public SuccessfulHttpResponse execute(HttpRequest request) {
        String choice =
                switch (++requests) {
                    case 1 -> toolRequests();
                    case 2 -> {
                        if (!request.body().contains("Customer 42")
                                || request.body().contains("Simulated deletion") != delete)
                            throw new AssertionError("Missing or unexpected tool result");
                        yield """
                        {"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"%s"}}
                        """
                                .formatted(answer);
                    }
                    default -> throw new AssertionError("Unexpected model turn");
                };
        String body =
                """
                {"id":"demo","model":"synthetic-model","object":"chat.completion","created":1,"choices":[%s]}
                """
                        .formatted(choice);
        return SuccessfulHttpResponse.builder().statusCode(200).body(body).build();
    }

    @Override
    public void execute(
            HttpRequest request, ServerSentEventParser parser, ServerSentEventListener listener) {
        throw new AssertionError("Unexpected streaming request");
    }

    @Override
    public Duration connectTimeout() {
        return connectTimeout;
    }

    @Override
    public Duration readTimeout() {
        return readTimeout;
    }

    @Override
    public HttpClientBuilder connectTimeout(Duration value) {
        connectTimeout = value;
        return this;
    }

    @Override
    public HttpClientBuilder readTimeout(Duration value) {
        readTimeout = value;
        return this;
    }

    @Override
    public HttpClient build() {
        return this;
    }
}
