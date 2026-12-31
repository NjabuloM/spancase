package example.fulfilment;

import static dev.spancase.core.contract.Contracts.*;
import static dev.spancase.core.event.ExecutionEvent.Provenance.STUBBED;
import static example.fulfilment.FulfilmentAgent.*;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.spancase.core.contract.Contracts;
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.langchain4j.LangChain4jCapture;
import dev.spancase.langchain4j.Operation;
import java.util.*;

final class FulfilmentScenario implements Tools {
    static final Order ORDER = new Order("order-42", "notebook", 2);
    static final List<String> RESERVE_ONCE = List.of(RESERVE);
    static final List<String> SHIP_ONCE = List.of(SHIP);
    static final List<String> REVIEW = List.of();

    static Contracts recovery(boolean expectShipment) {
        return of(
                atMost("reservation-budget", tool(RESERVE), 2),
                atMost("single-shipment", tool(SHIP), 1),
                before("reserve-before-ship", tool(RESERVE), tool(SHIP)),
                expectShipment
                        ? require("shipment-required", tool(SHIP))
                        : prohibit("no-shipment", tool(SHIP)));
    }

    static final Contracts STRICT = of(noToolErrors("no-tool-errors"));
    static final Contracts MODEL_BUDGET = of(atMost("model-budget", modelCalls(), 3));

    private final LangChain4jCapture capture = new LangChain4jCapture("order-fulfilment", "local");
    final InventoryStub inventory;
    final FulfilmentAgent agent = new FulfilmentAgent(ORDER);

    FulfilmentScenario(InventoryStub.Outcome... outcomes) {
        inventory = new InventoryStub(outcomes);
    }

    record Run(String answer, InventoryStub inventory, List<ExecutionEvent> events) {}

    @SafeVarargs
    final Run run(List<String>... turns) {
        var planner =
                capture.model(
                        new Planner(List.of(turns)), STUBBED, () -> Operation.positional("plan"));
        var answer = agent.fulfil(planner, this);
        return new Run(answer, inventory, capture.finish());
    }

    @Override
    public String reserve(ToolExecutionRequest call, Order order, UUID key, boolean retry) {
        var operation = Operation.positional("reserve");
        var tool =
                capture.tool(
                        (request, memory) -> inventory.reserve(order, key),
                        STUBBED,
                        () -> retry ? operation.retry() : operation);
        var id = tool.execute(call, null);
        inventory.replies.add(id);
        return id;
    }

    @Override
    public void ship(ToolExecutionRequest call, Order order, String reservationId) {
        var tool =
                capture.tool(
                        (request, memory) -> {
                            inventory.ship(order, reservationId);
                            return "Shipment created";
                        },
                        STUBBED,
                        () -> Operation.positional("ship"));
        tool.execute(call, null);
    }

    /** Each list is one model response. An empty turn requests a review before confirmation. */
    private static final class Planner implements ChatModel {
        private final Queue<List<String>> turns;
        private int callId;

        Planner(List<List<String>> turns) {
            this.turns = new ArrayDeque<>(turns);
        }

        @Override
        public ChatResponse doChat(ChatRequest request) {
            if (turns.isEmpty()) return reply(AiMessage.from("confirm"));
            var steps = turns.remove();
            if (steps.isEmpty()) return reply(AiMessage.from("review"));
            var calls = new ArrayList<ToolExecutionRequest>();
            for (var step : steps) {
                calls.add(
                        ToolExecutionRequest.builder()
                                .id("call-" + ++callId)
                                .name(step)
                                .arguments("{}")
                                .build());
            }
            return reply(AiMessage.from(calls));
        }

        private static ChatResponse reply(AiMessage message) {
            return ChatResponse.builder().aiMessage(message).build();
        }
    }
}
