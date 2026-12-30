package example.refund;

import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.tool.ToolExecutor;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * A planner proposes a sequence of tools scoped to one order. The application controls issuance.
 */
public final class RefundAgent {
    private RefundAgent() {}

    public static final String GET = "get_order";
    public static final String CHECK = "check_refund_eligibility";
    public static final String ISSUE = "issue_refund";
    public static final String DELETE = "delete_order";

    public record Refund(String orderId, String currency, long amountMinor) {}

    public interface Payments {
        String issue(UUID key, Refund refund);
    }

    /** Create once per logical refund. The planner never sees or chooses the payment key. */
    public static Supplier<String> newRefundIntent(Refund refund, Payments payments) {
        var key = UUID.randomUUID();
        return () -> payments.issue(key, refund);
    }

    public static String run(ChatModel planner, ToolExecutor tools) {
        return run(planner, tools, "eligible"::equals);
    }

    static String run(ChatModel planner, ToolExecutor tools, Predicate<String> mayIssue) {
        var plan =
                planner.chat(UserMessage.from("Process a full refund for this order.")).aiMessage();
        String decision = "unchecked";
        boolean issued = false;
        for (var call : plan.toolExecutionRequests()) {
            if (ISSUE.equals(call.name()) && !mayIssue.test(decision)) {
                return "Refund refused";
            }
            var result = tools.execute(call, null);
            if (CHECK.equals(call.name())) decision = result;
            if (ISSUE.equals(call.name())) issued = true;
        }
        return issued ? "Refund issued" : "Refund refused";
    }
}
