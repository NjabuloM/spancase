package example.lookup;

import static example.lookup.CustomerScenario.*;

import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.spancase.core.recording.CapturePolicy;
import dev.spancase.core.recording.RecordingStore;
import dev.spancase.junit.jupiter.SpanCaseExtension;
import dev.spancase.langchain4j.LangChain4jScenario;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/** Explicit selection and opt-in required. The default Surefire patterns exclude *IT. */
class CustomerLookupIT {
    @BeforeAll
    static void requireOptIn() {
        if (!"true".equals(System.getProperty("spancase.live")))
            throw new IllegalStateException("External calls require -Dspancase.live=true");
        for (String key : Set.of("OPENAI_API_KEY", "SPANCASE_OPENAI_MODEL")) {
            var value = System.getenv(key);
            if (value == null || value.isBlank()) throw new IllegalStateException("Set " + key);
        }
    }

    // Only the argument rule needs payloads. Verification never writes a recording.
    private static final CapturePolicy POLICY =
            new CapturePolicy(
                    Set.of(CapturePolicy.Category.TOOL_ARGUMENTS),
                    Set.of("customerId"),
                    Map.of(),
                    Set.of(),
                    Map.of());

    @RegisterExtension
    static final SpanCaseExtension verification =
            SpanCaseExtension.verify(
                    new RecordingStore(Path.of("target", "provider-checks"), SCENARIO, POLICY),
                    RULES,
                    execution ->
                            live(
                                    execution,
                                    OpenAiChatModel.builder()
                                            .apiKey(System.getenv("OPENAI_API_KEY"))
                                            .modelName(System.getenv("SPANCASE_OPENAI_MODEL"))
                                            .timeout(Duration.ofSeconds(30))
                                            .maxRetries(0)
                                            .maxCompletionTokens(256)
                                            .logRequests(false)
                                            .logResponses(false)
                                            .build()));

    @Test
    void verifyRevisedPrompt(LangChain4jScenario run) {
        ask(run, REVISED);
    }
}
