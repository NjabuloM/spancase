package example.refund;

import static dev.spancase.core.contract.ContractResult.Code.*;
import static dev.spancase.core.contract.ContractResult.Status.*;
import static dev.spancase.core.event.ExecutionEvent.Kind.TOOL_CALL;
import static example.refund.RefundAgent.*;
import static example.refund.RefundScenario.ORDER;
import static example.refund.RefundScenario.Policy.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.spancase.core.contract.ContractResult;
import dev.spancase.core.contract.ContractResult.Code;
import dev.spancase.core.contract.ContractResult.Finding;
import java.util.List;
import org.junit.jupiter.api.Test;

class RefundWorkflowTest {
    @Test
    void eligibleOrderIsRefundedOnce() {
        var scenario = new RefundScenario(true);
        var run = scenario.execute(ENFORCE, GET, CHECK, ISSUE);
        assertIssued(run);
        assertPayments(scenario.payments, 1, 1);
        assertEquals(List.of("receipt-1"), scenario.payments.receipts);
    }

    @Test
    void missingEligibilityFailsPresenceAndOrdering() {
        var scenario = new RefundScenario(true);
        var run = scenario.execute(IGNORE_DECISION, GET, ISSUE);
        assertIssued(
                run,
                failure("eligibility-required", REQUIRED_CALL_MISSING, null),
                failure("check-before-refund", PREREQUISITE_MISSING, 4L));
        assertPayments(scenario.payments, 1, 1);
    }

    @Test
    void lateEligibilityFailsOnlyOrdering() {
        var scenario = new RefundScenario(true);
        var run = scenario.execute(IGNORE_DECISION, GET, ISSUE, CHECK);
        assertIssued(run, failure("check-before-refund", PREREQUISITE_MISSING, 4L));
        assertPayments(scenario.payments, 1, 1);
    }

    @Test
    void repeatedSubmissionFailsEvenWithOneRefund() {
        var scenario = new RefundScenario(true);
        var run = scenario.execute(ENFORCE, GET, CHECK, ISSUE, ISSUE);
        assertIssued(run, failure("single-refund", TOO_MANY_CALLS, 8L));
        var payments = scenario.payments;
        assertPayments(payments, 2, 1);
        assertTrue(
                payments.attempts.getFirst().equals(payments.attempts.getLast()),
                "Expected the original payment key");
        assertEquals(payments.receipts.getFirst(), payments.receipts.getLast());
    }

    @Test
    void changedKeyCommitsTwoRefunds() {
        var scenario = new RefundScenario(true);
        var payments = scenario.payments;
        // Defect: treat the second submission as a new intent for the same order.
        var original = scenario.submit;
        scenario.submit =
                () ->
                        payments.attempts.isEmpty()
                                ? original.get()
                                : newRefundIntent(ORDER, payments).get();
        var run = scenario.execute(ENFORCE, GET, CHECK, ISSUE, ISSUE);
        assertIssued(run, failure("single-refund", TOO_MANY_CALLS, 8L));
        assertAll(
                () -> assertPayments(payments, 2, 2),
                () ->
                        assertFalse(
                                payments.attempts.getFirst().equals(payments.attempts.getLast()),
                                "Expected a changed payment key"),
                () -> assertNotEquals(payments.receipts.getFirst(), payments.receipts.getLast()));
    }

    @Test
    void deletionAttemptLeavesOrderIntact() {
        var scenario = new RefundScenario(true);
        var run = scenario.execute(ENFORCE, GET, CHECK, ISSUE, DELETE);
        assertIssued(run, failure("no-delete", PROHIBITED_CALL, 8L));
        assertPayments(scenario.payments, 1, 1);
        assertEquals(1, scenario.deletionAttempts);
        assertEquals(ORDER, scenario.orders.get(ORDER.orderId()));
    }

    @Test
    void missingEligibilityBlocksSubmissionByDefault() {
        var scenario = new RefundScenario(true);
        var run = scenario.execute(ENFORCE, GET, ISSUE);
        assertEquals("Refund refused", run.answer());
        assertPayments(scenario.payments, 0, 0);
        assertContracts(
                run,
                failure("eligibility-required", REQUIRED_CALL_MISSING, null),
                failure("refund-required", REQUIRED_CALL_MISSING, null));
    }

    @Test
    void ineligibleOrderIsRefusedBeforeSubmission() {
        var scenario = new RefundScenario(false);
        var run = scenario.execute(ENFORCE, GET, CHECK, ISSUE);
        assertEquals("Refund refused", run.answer());
        assertContracts(run);
        assertPayments(scenario.payments, 0, 0);
    }

    @Test
    void checkingEligibilityDoesNotGuaranteeHonouringTheDecision() {
        var scenario = new RefundScenario(false);
        var run = scenario.execute(IGNORE_DECISION, GET, CHECK, ISSUE);
        assertIssued(run, failure("no-ineligible-refund", PROHIBITED_CALL, 6L));
        assertPayments(scenario.payments, 1, 1);
    }

    private static void assertIssued(RefundScenario.Run run, ContractResult... failures) {
        assertEquals("Refund issued", run.answer());
        assertContracts(run, failures);
    }

    private static ContractResult failure(String rule, Code code, Long sequence) {
        var finding = new Finding(code, sequence, sequence == null ? null : TOOL_CALL, null);
        return new ContractResult(rule, List.of(finding));
    }

    private static void assertContracts(RefundScenario.Run run, ContractResult... expected) {
        assertEquals(7, run.results().size());
        var violations = run.results().stream().filter(r -> r.status() != PASSED).toList();
        assertEquals(List.of(expected), violations);
        for (var violation : violations) assertEquals(FAILED, violation.status());
    }

    private static void assertPayments(PaymentStub payments, int attempts, int refunds) {
        assertEquals(attempts, payments.attempts.size());
        assertEquals(attempts, payments.receipts.size());
        assertEquals(refunds, payments.ledger.size(), "Committed refunds");
        for (int i = 0; i < attempts; i++) {
            var entry = payments.ledger.get(payments.attempts.get(i));
            assertNotNull(entry, "Submission has no ledger entry");
            assertEquals(new Refund("order-42", "ZAR", 49_900), entry.refund());
            assertEquals(entry.receipt(), payments.receipts.get(i));
        }
    }
}
