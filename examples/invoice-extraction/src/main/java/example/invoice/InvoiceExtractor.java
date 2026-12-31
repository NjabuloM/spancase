package example.invoice;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.langchain4j.model.chat.ChatModel;
import java.math.BigDecimal;
import java.util.function.Consumer;

/** Map the model's four fields to the JSON sent to the accounting service. */
public final class InvoiceExtractor {
    private final ChatModel model;
    private final Consumer<ObjectNode> customise;

    public InvoiceExtractor(ChatModel model) {
        this(model, invoice -> {});
    }

    InvoiceExtractor(ChatModel model, Consumer<ObjectNode> customise) {
        this.model = model;
        this.customise = customise;
    }

    public String extract(String document) {
        String answer =
                model.chat(
                        "Return invoice number, supplier, currency and decimal total separated by |.\n"
                                + document);
        var fields = answer.split("\\|", -1);
        if (fields.length != 4) throw new IllegalArgumentException("Expected four invoice fields");
        var invoice =
                JsonNodeFactory.instance
                        .objectNode()
                        .put("invoiceNumber", fields[0])
                        .put("supplier", fields[1])
                        .put("currency", fields[2])
                        .put("total", new BigDecimal(fields[3]));
        customise.accept(invoice);
        return invoice.toString();
    }
}
