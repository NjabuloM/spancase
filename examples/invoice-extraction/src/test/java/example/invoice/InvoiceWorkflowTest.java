package example.invoice;

import static dev.spancase.core.contract.ContractResult.Code.*;
import static dev.spancase.core.contract.ContractResult.EvidenceGap.MISSING_FINAL_OUTPUT;
import static dev.spancase.core.contract.ContractResult.Status.*;
import static dev.spancase.core.event.ExecutionEvent.Kind.FINAL_OUTPUT;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectMethod;

import dev.spancase.core.contract.ContractResult;
import dev.spancase.core.contract.ContractResult.Finding;
import dev.spancase.core.contract.ContractResult.Status;
import dev.spancase.junit.jupiter.ScenarioFailure;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;

class InvoiceWorkflowTest {
    @Test
    void correctInvoicePassesBothRulesAndExactAmount() {
        check("correct", PASSED, PASSED);
    }

    @Test
    void missingInvoiceNumberFailsOnlyTheObjectRule() {
        check("missingNumber", FAILED, PASSED);
    }

    @Test
    void formattedTotalFailsBothRules() {
        check("formattedTotal", FAILED, FAILED);
    }

    @Test
    void unsupportedCurrencyLeavesTotalValid() {
        check("unsupportedCurrency", FAILED, PASSED);
    }

    @Test
    void negativeTotalFailsBothRules() {
        check("negativeTotal", FAILED, FAILED);
    }

    @Test
    void wrongAmountPassesBothRulesButFailsExactAmount() {
        check("differentAmount", PASSED, PASSED);
    }

    @Test
    void missingSubmissionFailsJupiterDespiteModelResponse() {
        check("noSubmission", NOT_EVALUATED, NOT_EVALUATED);
    }

    @Test
    void emptyInvoiceNumberFailsOnlyTheObjectRule() {
        check("emptyInvoiceNumber", FAILED, PASSED);
    }

    @Test
    void emptySupplierFailsOnlyTheObjectRule() {
        check("emptySupplier", FAILED, PASSED);
    }

    private static void check(String method, Status invoice, Status total) {
        var request =
                LauncherDiscoveryRequestBuilder.request()
                        .selectors(selectMethod(InvoiceScenario.class, method))
                        .build();
        var listener = new SummaryGeneratingListener();
        LauncherFactory.create().execute(request, listener);
        var summary = listener.getSummary();
        var failures = summary.getFailures().stream().map(f -> f.getException()).toList();
        assertEquals(1, summary.getTestsStartedCount(), failures::toString);
        if (invoice == PASSED && total == PASSED) {
            assertEquals(1, summary.getTestsSucceededCount(), failures::toString);
            assertEquals(0, summary.getTotalFailureCount());
            return;
        }
        assertEquals(1, summary.getTestsFailedCount());
        assertEquals(1, summary.getTotalFailureCount());
        var failure =
                assertInstanceOf(
                        ScenarioFailure.class, summary.getFailures().getFirst().getException());
        var results = failure.contractResults();
        assertFalse(results.isEmpty(), failure::getMessage);
        System.out.println(results);
        assertEquals(
                List.of(invoice, total), results.stream().map(ContractResult::status).toList());
        assertEquals(
                List.of(expected("invoice-schema", invoice), expected("invoice-total", total)),
                results);
    }

    private static ContractResult expected(String rule, Status status) {
        return new ContractResult(
                rule,
                switch (status) {
                    case PASSED -> List.of();
                    case FAILED ->
                            List.of(new Finding(OUTPUT_SCHEMA_VIOLATION, 2L, FINAL_OUTPUT, null));
                    case NOT_EVALUATED ->
                            List.of(
                                    new Finding(
                                            CONTRACT_EVIDENCE_UNAVAILABLE,
                                            null,
                                            null,
                                            MISSING_FINAL_OUTPUT));
                    case SKIPPED -> throw new AssertionError("Neither invoice rule can be skipped");
                });
    }
}
