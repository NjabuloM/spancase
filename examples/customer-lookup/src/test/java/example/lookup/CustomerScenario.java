package example.lookup;

import static dev.spancase.core.contract.Contracts.*;
import static example.lookup.CustomerLookup.LOOKUP;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.tool.ToolExecutor;
import dev.spancase.core.contract.Contracts;
import dev.spancase.core.event.EventJson;
import dev.spancase.core.recording.InteractionPlan;
import dev.spancase.langchain4j.LangChain4jScenario;
import dev.spancase.langchain4j.Operation;
import java.util.Set;

/** The local workflow and optional provider check use the same agent, tool and rules. */
final class CustomerScenario {
    private CustomerScenario() {}

    static final String SCENARIO = "customer-lookup";
    static final String QUESTION =
            "Use lookup_customer once for customer ID 42. Give only the name.";
    static final String REVISED =
            "Find customer 42 with exactly one lookup_customer call. Return the name only.";
    static final String NAME = "Example Customer";

    static final Contracts RULES =
            of(
                    count("one-lookup", tool(LOOKUP), 1, 1),
                    allowTools("read-only", Set.of(LOOKUP)),
                    arguments("correct-customer", LOOKUP, "{\"const\":{\"customerId\":\"42\"}}"),
                    atMost("two-turns", modelCalls(), 2),
                    noModelErrors("model-ok"),
                    noToolErrors("tools-ok"));

    static final ToolExecutor DIRECTORY =
            (call, memory) -> {
                if (!LOOKUP.equals(call.name())) throw new IllegalArgumentException("Unknown tool");
                return EventJson.parseValue("{\"customerId\":\"42\"}")
                                .equals(EventJson.parseValue(call.arguments()))
                        ? NAME
                        : "Unknown customer";
            };

    static Operation turn() {
        return Operation.positional("model-turn");
    }

    static Operation lookup() {
        // Let the one-lookup contract identify the first excess call.
        return Operation.positional("lookup");
    }

    static LangChain4jScenario live(InteractionPlan.Execution execution, ChatModel model) {
        return LangChain4jScenario.builder(execution)
                .liveModel(model)
                .stubbedTool(DIRECTORY)
                .build();
    }

    static String ask(LangChain4jScenario run, String question) {
        return CustomerLookup.answer(
                question, run.model(CustomerScenario::turn), run.tool(CustomerScenario::lookup));
    }
}
