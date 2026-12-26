package dev.spancase.junit.jupiter;

import dev.spancase.langchain4j.LangChain4jScenario;
import java.nio.file.Path;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/** Explicitly selected integration test. The default Maven test patterns exclude *IT. */
class OpenAiVerificationIT {
    @BeforeAll
    static void preflight() {
        checkConfiguration(System.getProperty("spancase.live"), System::getenv);
    }

    static void checkConfiguration(String enabled, Function<String, String> environment) {
        if (!"true".equals(enabled))
            throw new IllegalStateException("External calls require -Dspancase.live=true");
        for (String name : new String[] {"OPENAI_API_KEY", "SPANCASE_OPENAI_MODEL"}) {
            String value = environment.apply(name);
            if (value == null || value.isBlank())
                throw new IllegalStateException("Set " + name + " for the live test");
        }
    }

    @RegisterExtension
    static final SpanCaseExtension verification =
            CustomerVerification.verify(
                    Path.of("target", "live-checks"),
                    () ->
                            CustomerVerification.provider(
                                            System.getenv("OPENAI_API_KEY"),
                                            System.getenv("SPANCASE_OPENAI_MODEL"))
                                    .build());

    @Test
    void customerLookupIsReadOnly(LangChain4jScenario run) {
        CustomerVerification.ask(run);
    }
}
