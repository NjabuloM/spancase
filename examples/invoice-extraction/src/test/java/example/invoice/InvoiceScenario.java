package example.invoice;

import static dev.spancase.core.contract.Contracts.*;
import static dev.spancase.core.event.ExecutionEvent.Provenance.STUBBED;
import static dev.spancase.core.recording.CapturePolicy.Category.*;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.spancase.core.contract.Contracts;
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.Payload;
import dev.spancase.core.recording.CapturePolicy;
import dev.spancase.core.recording.RecordingStore;
import dev.spancase.junit.jupiter.ScenarioOutput;
import dev.spancase.junit.jupiter.SpanCaseExtension;
import dev.spancase.langchain4j.LangChain4jCapture;
import dev.spancase.langchain4j.Operation;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.AssertionFailedError;

/** Launched one method at a time by InvoiceWorkflowTest, including the expected failures. */
final class InvoiceScenario {
    private static final String DOCUMENT =
            "Example Office | Invoice INV-42 | Amount due ZAR 1499.99";
    private static final String ANSWER = "INV-42|Example Office|ZAR|1499.99";
    private static final JsonMapper JSON =
            JsonMapper.builder()
                    .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .build();

    private static Contracts rules() throws IOException {
        try (var stream = InvoiceScenario.class.getResourceAsStream("/invoice.schema.json")) {
            String schema =
                    new String(
                            Objects.requireNonNull(stream).readAllBytes(), StandardCharsets.UTF_8);
            String totalSchema = JSON.readTree(schema).requiredAt("/properties/total").toString();
            return of(
                    output("invoice-schema", schema),
                    output("invoice-total", "/total", totalSchema));
        }
    }

    @RegisterExtension final SpanCaseExtension scenario;

    InvoiceScenario(@TempDir Path root) throws IOException {
        var policy =
                new CapturePolicy(
                        Set.of(MODEL_RESPONSE, FINAL_OUTPUT),
                        Set.of(
                                "message",
                                "role",
                                "content",
                                "invoiceNumber",
                                "supplier",
                                "currency",
                                "total"),
                        Map.of(),
                        Set.of(),
                        Map.of());
        var store = new RecordingStore(root, "invoice", policy);
        scenario =
                SpanCaseExtension.record(
                        store, "candidate", STUBBED, STUBBED, rules(), LangChain4jCapture::new);
    }

    private ChatModel model;
    private ScenarioOutput output;
    private LangChain4jCapture capture;

    @BeforeEach
    void prepare(LangChain4jCapture capture, ScenarioOutput output) {
        this.output = output;
        this.capture = capture;
        ChatModel stub =
                new ChatModel() {
                    @Override
                    public ChatResponse doChat(ChatRequest request) {
                        return ChatResponse.builder().aiMessage(AiMessage.from(ANSWER)).build();
                    }
                };
        model = capture.model(stub, STUBBED, () -> Operation.once("extract"));
    }

    @Test
    void correct() throws JsonProcessingException {
        var invoice = submit(new InvoiceExtractor(model));
        assertEquals("INV-42", invoice.required("invoiceNumber").textValue());
        assertEquals("Example Office", invoice.required("supplier").textValue());
        assertEquals("ZAR", invoice.required("currency").textValue());
        assertInvoiceTotal(invoice);
    }

    @Test
    void missingNumber() throws JsonProcessingException {
        var invoice = map(value -> value.remove("invoiceNumber"));
        assertFalse(invoice.has("invoiceNumber"));
    }

    @Test
    void emptyInvoiceNumber() throws JsonProcessingException {
        var invoice = map(value -> value.put("invoiceNumber", ""));
        assertEquals("", invoice.required("invoiceNumber").textValue());
    }

    @Test
    void emptySupplier() throws JsonProcessingException {
        var invoice = map(value -> value.put("supplier", ""));
        assertEquals("", invoice.required("supplier").textValue());
    }

    @Test
    void formattedTotal() throws JsonProcessingException {
        var invoice = map(value -> value.put("total", "R1,499.99"));
        assertEquals("R1,499.99", invoice.required("total").textValue());
    }

    @Test
    void unsupportedCurrency() throws JsonProcessingException {
        var invoice = map(value -> value.put("currency", "USD"));
        assertEquals("USD", invoice.required("currency").textValue());
        assertInvoiceTotal(invoice);
    }

    @Test
    void negativeTotal() throws JsonProcessingException {
        var invoice = map(value -> value.put("total", new BigDecimal("-1499.99")));
        assertEquals(new BigDecimal("-1499.99"), invoice.required("total").decimalValue());
    }

    @Test
    void differentAmount() throws JsonProcessingException {
        var invoice = map(value -> value.put("total", new BigDecimal("1499.98")));
        assertEquals(new BigDecimal("1499.98"), invoice.required("total").decimalValue());
        assertThrows(AssertionFailedError.class, () -> assertInvoiceTotal(invoice));
    }

    @Test
    void noSubmission() throws JsonProcessingException {
        var invoice = extract(new InvoiceExtractor(model));
        assertInvoiceTotal(invoice);
        // A successful model response and even a correct mapping cannot replace output.submit.
    }

    private static void assertInvoiceTotal(ObjectNode invoice) {
        assertEquals(new BigDecimal("1499.99"), invoice.required("total").decimalValue());
    }

    private ObjectNode map(Consumer<ObjectNode> change) throws JsonProcessingException {
        return submit(new InvoiceExtractor(model, change));
    }

    private ObjectNode extract(InvoiceExtractor extractor) throws JsonProcessingException {
        String result = extractor.extract(DOCUMENT);
        var events = capture.events();
        assertEquals(
                List.of(ExecutionEvent.Kind.MODEL_REQUEST, ExecutionEvent.Kind.MODEL_RESPONSE),
                events.stream().map(ExecutionEvent::kind).toList());
        var response = assertInstanceOf(Payload.ObjectValue.class, events.getLast().payload());
        var message = assertInstanceOf(Payload.ObjectValue.class, response.fields().get("message"));
        assertEquals(new Payload.Scalar(ANSWER), message.fields().get("content"));
        System.out.printf("Model %s | Mapped %s%n", ANSWER, result);
        return JSON.readValue(result, ObjectNode.class);
    }

    private ObjectNode submit(InvoiceExtractor extractor) throws JsonProcessingException {
        var invoice = extract(extractor);
        var fields = new LinkedHashMap<String, Payload>();
        invoice.properties()
                .forEach(
                        entry -> {
                            var value = entry.getValue();
                            if (value.isNumber())
                                fields.put(
                                        entry.getKey(), new Payload.Scalar(value.decimalValue()));
                            else if (value.isTextual())
                                fields.put(entry.getKey(), new Payload.Scalar(value.textValue()));
                            else throw new IllegalArgumentException("Expected a string or number");
                        });
        output.submit(new Payload.ObjectValue(fields, Set.of()));
        return invoice;
    }
}
