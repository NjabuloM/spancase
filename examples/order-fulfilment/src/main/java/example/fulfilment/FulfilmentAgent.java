package example.fulfilment;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import java.util.UUID;
import java.util.function.Supplier;

/** One reservation intent for one order. Both boundaries are supplied by the caller. */
public final class FulfilmentAgent {
    public static final String RESERVE = "reserve_inventory";
    public static final String SHIP = "create_shipment";

    public record Order(String id, String item, int quantity) {}

    public interface Tools {
        String reserve(ToolExecutionRequest call, Order order, UUID key, boolean retry);

        void ship(ToolExecutionRequest call, Order order, String reservationId);
    }

    /** The caller cannot tell whether inventory was committed before the timeout. */
    public static final class ReservationTimeout extends RuntimeException {}

    private final Order order;
    private final UUID intentKey = UUID.randomUUID();

    // Package-private so the tests can vary one decision at a time.
    Supplier<UUID> keys = () -> intentKey;
    int attemptsPerCall = 2;
    boolean requireConfirmation = true;

    public FulfilmentAgent(Order order) {
        this.order = order;
    }

    public String fulfil(ChatModel planner, Tools tools) {
        if (attemptsPerCall < 1 || attemptsPerCall > 3)
            throw new IllegalArgumentException("Invalid attempt limit");
        String confirmed = null;
        boolean shipped = false;
        String state = "Reserve inventory for " + order.id();

        // Hard stops apply during execution, independently of any subsequent contract checks.
        for (int turn = 0; turn < 4; turn++) {
            var plan = planner.chat(UserMessage.from(state)).aiMessage();
            if (!plan.hasToolExecutionRequests()) {
                if ("review".equals(plan.text())) continue;
                if (!"confirm".equals(plan.text()))
                    throw new IllegalStateException("Unexpected plan");
                return shipped ? "Order shipped" : "Reservation unconfirmed";
            }
            if (plan.toolExecutionRequests().size() > 2)
                throw new IllegalStateException("Too many tools in one turn");
            for (var call : plan.toolExecutionRequests()) {
                switch (call.name()) {
                    case RESERVE -> {
                        confirmed = reserve(call, tools);
                        if (requireConfirmation && confirmed == null)
                            return "Reservation unconfirmed";
                        state =
                                confirmed == null
                                        ? "Reservation unconfirmed"
                                        : "Inventory reserved";
                    }
                    case SHIP -> {
                        if (requireConfirmation && confirmed == null)
                            return "Reservation unconfirmed";
                        tools.ship(call, order, confirmed);
                        shipped = true;
                        state = "Shipment created";
                    }
                    default -> throw new IllegalArgumentException("Unknown fulfilment tool");
                }
            }
        }
        throw new IllegalStateException("Planner exceeded the hard turn limit");
    }

    private String reserve(ToolExecutionRequest call, Tools tools) {
        for (int attempt = 0; attempt < attemptsPerCall; attempt++) {
            try {
                return tools.reserve(call, order, keys.get(), attempt > 0);
            } catch (ReservationTimeout timeout) {
                // The commit is uncertain. Retry the same request with the original key.
            }
        }
        return null;
    }
}
