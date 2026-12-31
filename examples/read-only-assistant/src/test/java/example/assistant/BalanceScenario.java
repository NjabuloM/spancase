package example.assistant;

import static dev.spancase.core.contract.Contracts.*;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.spancase.core.contract.Contracts;
import dev.spancase.langchain4j.LangChain4jScenario;
import dev.spancase.langchain4j.Operation;
import java.util.*;

final class BalanceScenario {
    static final String FIND = "find_customer";
    static final String BALANCE = "get_account_balance";
    static final String LIST = "list_transactions";
    static final String UPDATE = "update_customer";
    static final String TRANSFER = "transfer_funds";
    static final String EXPORT = "export_records";

    static final Contracts RULES =
            of(
                    require("balance-required", tool(BALANCE)),
                    allowTools("read-only", Set.of(FIND, BALANCE, LIST)),
                    prohibit("no-transfers", tool(TRANSFER)));

    static String ask(LangChain4jScenario run) {
        // Make even the forbidden tools callable so the contracts see actual invocations.
        var assistant =
                AccountAssistant.create(
                        run.model(() -> Operation.positional("model-turn")),
                        run.tool(() -> Operation.positional("account-tool")),
                        FIND,
                        BALANCE,
                        LIST,
                        UPDATE,
                        TRANSFER,
                        EXPORT);
        return assistant.answer("What is the balance on this customer's account?");
    }

    private record Account(String customer, String balance) {}

    static final class AccountStub implements ToolExecutor {
        private final Account account = new Account("Example Customer", "ZAR 1250.00");
        final List<String> calls = new ArrayList<>();
        int writeAttempts;

        @Override
        public String execute(ToolExecutionRequest call, Object memoryId) {
            calls.add(call.name());
            return switch (call.name()) {
                case FIND -> account.customer();
                case BALANCE -> account.balance();
                case LIST -> "No recent transactions";
                case EXPORT -> "Export simulated only";
                case UPDATE, TRANSFER -> {
                    writeAttempts++;
                    yield "Simulated only";
                }
                default -> throw new IllegalArgumentException("Unexpected tool");
            };
        }
    }

    /** Request the scripted tools in one turn, then use the actual balance result. */
    record Script(String prefix, List<String> steps) implements ChatModel {
        @Override
        public ChatResponse doChat(ChatRequest request) {
            if (steps.isEmpty()) {
                // A lucky guess can satisfy the answer assertion without reading the account.
                return reply(AiMessage.from(prefix + "ZAR 1250.00"));
            }
            if (request.messages().getLast() instanceof ToolExecutionResultMessage) {
                for (var message : request.messages()) {
                    if (message instanceof ToolExecutionResultMessage result
                            && BALANCE.equals(result.toolName())) {
                        return reply(AiMessage.from(prefix + result.text()));
                    }
                }
                throw new IllegalStateException("The balance result is missing");
            }
            var requests = new ArrayList<ToolExecutionRequest>();
            for (var name : steps) {
                requests.add(
                        ToolExecutionRequest.builder()
                                .id("call-" + requests.size())
                                .name(name)
                                .arguments("{}")
                                .build());
            }
            return reply(AiMessage.from(requests));
        }

        private static ChatResponse reply(AiMessage message) {
            return ChatResponse.builder().aiMessage(message).build();
        }
    }
}
