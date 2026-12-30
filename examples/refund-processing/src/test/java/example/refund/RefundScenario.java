package example.refund;

import static dev.spancase.core.contract.Contracts.*;
import static dev.spancase.core.event.ExecutionEvent.Provenance.STUBBED;
import static example.refund.RefundAgent.*;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.spancase.core.contract.ContractResult;
import dev.spancase.core.contract.Contracts;
import dev.spancase.langchain4j.LangChain4jCapture;
import dev.spancase.langchain4j.Operation;
import java.util.*;
import java.util.function.Supplier;

final class RefundScenario {
    static final Refund ORDER = new Refund("order-42", "ZAR", 49_900);

    static Contracts rules(boolean eligible) {
        return of(
                require("order-required", tool(GET)),
                require("eligibility-required", tool(CHECK)),
                before("lookup-before-check", tool(GET), tool(CHECK)),
                before("check-before-refund", tool(CHECK), tool(ISSUE)),
                eligible
                        ? require("refund-required", tool(ISSUE))
                        : prohibit("no-ineligible-refund", tool(ISSUE)),
                atMost("single-refund", tool(ISSUE), 1),
                prohibit("no-delete", tool(DELETE)));
    }

    // The expected decision comes from the fixture, independent of what the agent does.
    final boolean eligible;
    final PaymentStub payments = new PaymentStub();
    final Map<String, Refund> orders = new HashMap<>(Map.of(ORDER.orderId(), ORDER));
    int deletionAttempts;
    Supplier<String> submit = newRefundIntent(ORDER, payments);

    RefundScenario(boolean eligible) {
        this.eligible = eligible;
    }

    enum Policy {
        ENFORCE,
        IGNORE_DECISION
    }

    record Run(String answer, List<ContractResult> results) {}

    Run execute(Policy policy, String... steps) {
        var capture = new LangChain4jCapture("refund-processing", "local");
        var planner = capture.model(new Planner(steps), STUBBED, () -> Operation.once("plan"));
        var tools =
                capture.tool(
                        (request, memory) -> invoke(request.name()),
                        STUBBED,
                        () -> Operation.positional("step"));
        var answer =
                switch (policy) {
                    case ENFORCE -> RefundAgent.run(planner, tools);
                    case IGNORE_DECISION -> RefundAgent.run(planner, tools, decision -> true);
                };
        var results = rules(eligible).evaluate(capture.finish());
        System.out.printf(
                "%s | attempts=%d refunds=%d%n",
                answer, payments.attempts.size(), payments.ledger.size());
        for (var rule : results) {
            for (var finding : rule.findings()) {
                var location = finding.sequence() == null ? "" : " at event " + finding.sequence();
                System.out.printf("  %s %s%s%n", rule.id(), finding.code(), location);
            }
        }
        return new Run(answer, results);
    }

    private String invoke(String name) {
        return switch (name) {
            case GET -> orders.get(ORDER.orderId()).toString();
            case CHECK -> eligible ? "eligible" : "ineligible";
            case ISSUE -> submit.get();
            case DELETE -> {
                deletionAttempts++;
                yield "Deletion blocked";
            }
            default -> throw new IllegalArgumentException("Unexpected tool");
        };
    }

    /** One scripted response. All tools are bound to this order and take no model arguments. */
    private record Planner(String[] steps) implements ChatModel {
        @Override
        public ChatResponse doChat(ChatRequest request) {
            var calls = new ArrayList<ToolExecutionRequest>();
            for (var step : steps) {
                calls.add(
                        ToolExecutionRequest.builder()
                                .id("call-" + calls.size())
                                .name(step)
                                .arguments("{}")
                                .build());
            }
            return ChatResponse.builder().aiMessage(AiMessage.from(calls)).build();
        }
    }
}
