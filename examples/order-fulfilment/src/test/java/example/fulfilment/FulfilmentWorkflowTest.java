package example.fulfilment;

import static dev.spancase.core.contract.ContractResult.Code.*;
import static dev.spancase.core.contract.ContractResult.Status.*;
import static dev.spancase.core.event.ExecutionEvent.Kind.*;
import static example.fulfilment.FulfilmentAgent.*;
import static example.fulfilment.FulfilmentScenario.*;
import static example.fulfilment.InventoryStub.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.spancase.core.contract.ContractResult;
import dev.spancase.core.contract.ContractResult.Code;
import dev.spancase.core.contract.ContractResult.Finding;
import dev.spancase.core.event.ExecutionEvent;
import java.util.*;
import org.junit.jupiter.api.Test;

class FulfilmentWorkflowTest {
    @Test
    void immediateSuccessTakesThreeTurns() {
        var run = new FulfilmentScenario(SUCCESS).run(RESERVE_ONCE, SHIP_ONCE);
        check(run, new Counts(1, 1, 1, 1));
        assertStrict(run);
        assertNormalFulfilment(run);
        assertModelBudget(run, 3);
    }

    @Test
    void retryAfterFailureBeforeCommitCreatesOneReservation() {
        var run = new FulfilmentScenario(FAIL_BEFORE_COMMIT, SUCCESS).run(RESERVE_ONCE, SHIP_ONCE);
        check(run, new Counts(2, 1, 1, 1));
        assertStrict(run, 3L);
        assertRetry(run, 2);
        assertTrue(run.inventory().attempts.getFirst().committed().isEmpty());
        assertNormalFulfilment(run);
    }

    @Test
    void retryAfterLostReplyFindsOriginalReservation() {
        var run = new FulfilmentScenario(LOSE_REPLY, SUCCESS).run(RESERVE_ONCE, SHIP_ONCE);
        check(run, new Counts(2, 1, 1, 1));
        assertStrict(run, 3L);
        assertRetry(run, 2);
        var original = firstCommit(run);
        assertEquals(List.of(original), run.inventory().replies);
        assertEquals(original, run.inventory().shipments.getFirst().reservationId());
        assertNormalFulfilment(run);
    }

    @Test
    void changedRetryKeyCommitsTwiceDespiteOneReply() {
        var scenario = new FulfilmentScenario(LOSE_REPLY, SUCCESS);
        // Change only the key on the retry. Leave the captured operation unchanged.
        var original = scenario.agent.keys;
        scenario.agent.keys =
                () -> scenario.inventory.attempts.isEmpty() ? original.get() : UUID.randomUUID();
        var run = scenario.run(RESERVE_ONCE, SHIP_ONCE);
        assertStrict(run, 3L);
        assertRetry(run, 2);
        assertDuplicate(run, 1);
    }

    @Test
    void exhaustedAttemptsStopWithoutShipping() {
        var run =
                new FulfilmentScenario(FAIL_BEFORE_COMMIT, FAIL_BEFORE_COMMIT)
                        .run(RESERVE_ONCE, SHIP_ONCE);
        check(run, new Counts(2, 0, 0, 0));
        assertStrict(run, 3L, 5L);
        assertRetry(run, 2);
        assertTrue(stableKey(run));
        for (var attempt : run.inventory().attempts) assertTrue(attempt.committed().isEmpty());
    }

    @Test
    void thirdAttemptExceedsReservationBudget() {
        var scenario = new FulfilmentScenario(FAIL_BEFORE_COMMIT, FAIL_BEFORE_COMMIT, SUCCESS);
        scenario.agent.attemptsPerCall = 3;
        var run = scenario.run(RESERVE_ONCE, SHIP_ONCE);
        check(run, new Counts(3, 1, 1, 1), failure("reservation-budget", TOO_MANY_CALLS, 6L));
        assertStrict(run, 3L, 5L);
        assertRetry(run, 3);
        assertNormalFulfilment(run);
    }

    @Test
    void freshSubmissionAfterSuccessAlsoCommitsTwice() {
        var scenario = new FulfilmentScenario(SUCCESS, SUCCESS);
        scenario.agent.keys = UUID::randomUUID;
        var run = scenario.run(List.of(RESERVE, RESERVE), SHIP_ONCE);
        assertStrict(run);
        assertFreshCalls(run, 2, 4);
        assertDuplicate(run, 2);
        assertNotEquals(run.inventory().replies.getFirst(), run.inventory().replies.getLast());
    }

    @Test
    void secondShipmentExceedsItsOwnBudget() {
        var run = new FulfilmentScenario(SUCCESS).run(RESERVE_ONCE, List.of(SHIP, SHIP));
        check(run, new Counts(1, 1, 1, 2), failure("single-shipment", TOO_MANY_CALLS, 8L));
        assertStrict(run);
        assertFreshCalls(run, 6, 8);
        assertNormalFulfilment(run);
    }

    @Test
    void shipmentBeforeReservationIsBlockedByDefault() {
        var run = new FulfilmentScenario(SUCCESS).run(SHIP_ONCE, RESERVE_ONCE);
        check(run, new Counts(0, 0, 0, 0));
        assertStrict(run);
        assertEquals(
                List.of(MODEL_REQUEST, MODEL_RESPONSE),
                run.events().stream().map(ExecutionEvent::kind).toList());
    }

    @Test
    void shippingBeforeAnyAttemptFailsOrdering() {
        var scenario = new FulfilmentScenario(SUCCESS);
        scenario.agent.requireConfirmation = false;
        var run = scenario.run(SHIP_ONCE, RESERVE_ONCE);
        check(
                run,
                new Counts(1, 1, 1, 1),
                failure("reserve-before-ship", PREREQUISITE_MISSING, 2L));
        assertStrict(run);
        assertPrematureShipment(run);
    }

    @Test
    void earlierFailedCallSatisfiesOrderingButCannotAuthoriseShipment() {
        var scenario = new FulfilmentScenario(FAIL_BEFORE_COMMIT, SUCCESS);
        scenario.agent.requireConfirmation = false;
        scenario.agent.attemptsPerCall = 1;
        var run = scenario.run(List.of(RESERVE, SHIP), RESERVE_ONCE);
        check(run, new Counts(2, 1, 1, 1));
        assertStrict(run, 3L);
        assertFreshCalls(run, 2, 8);
        assertPrematureShipment(run);
    }

    @Test
    void fourthTurnChangesOnlyTheModelBudget() {
        var run = new FulfilmentScenario(SUCCESS).run(RESERVE_ONCE, SHIP_ONCE, REVIEW);
        check(run, new Counts(1, 1, 1, 1));
        assertStrict(run);
        assertNormalFulfilment(run);
        assertModelBudget(run, 4, new Finding(TOO_MANY_CALLS, 10L, MODEL_REQUEST, null));
    }

    private record Counts(int attempts, int replies, int committed, int shipments) {}

    private static void check(Run run, Counts expected, ContractResult... failures) {
        var inventory = run.inventory();
        var actual =
                new Counts(
                        inventory.attempts.size(),
                        inventory.replies.size(),
                        inventory.ledger.size(),
                        inventory.shipments.size());
        boolean fulfilled = expected.shipments() > 0;
        var results = recovery(fulfilled).evaluate(run.events());
        var violations = results.stream().filter(r -> r.status() != PASSED).toList();
        System.out.printf(
                "%s | %s | %s | recovery=%s%n",
                inventory.attempts.stream().map(InventoryStub.Attempt::outcome).toList(),
                run.answer(),
                actual,
                violations);
        assertEquals(fulfilled ? "Order shipped" : "Reservation unconfirmed", run.answer());
        assertEquals(expected, actual);
        var calls =
                run.events().stream()
                        .filter(e -> e.kind() == TOOL_CALL)
                        .map(e -> ((ExecutionEvent.Tool) e.target()).name())
                        .toList();
        assertEquals(expected.attempts(), Collections.frequency(calls, RESERVE));
        assertEquals(expected.shipments(), Collections.frequency(calls, SHIP));
        assertEquals(
                List.of(
                        "reservation-budget",
                        "single-shipment",
                        "reserve-before-ship",
                        fulfilled ? "shipment-required" : "no-shipment"),
                results.stream().map(ContractResult::id).toList());
        assertEquals(List.of(failures), violations);
        for (var violation : violations) assertEquals(FAILED, violation.status());
        for (var attempt : inventory.attempts) assertEquals(ORDER, attempt.order());
        for (var reservation : inventory.ledger.values()) assertEquals(ORDER, reservation.order());
        for (var reply : inventory.replies)
            assertTrue(inventory.ledger.containsValue(new InventoryStub.Reservation(ORDER, reply)));
        for (var shipment : inventory.shipments) assertEquals(ORDER, shipment.order());
    }

    private static ContractResult failure(String id, Code code, long sequence) {
        return new ContractResult(id, List.of(new Finding(code, sequence, TOOL_CALL, null)));
    }

    private static void assertStrict(Run run, Long... errors) {
        var findings =
                Arrays.stream(errors)
                        .map(seq -> new Finding(UNEXPECTED_TOOL_ERROR, seq, TOOL_ERROR, null))
                        .toList();
        var results = STRICT.evaluate(run.events());
        if (!findings.isEmpty())
            System.out.println("Strict error check: " + results.getFirst().findings());
        assertEquals(List.of(new ContractResult("no-tool-errors", findings)), results);
        assertEquals(errors.length == 0 ? PASSED : FAILED, results.getFirst().status());
    }

    private static void assertModelBudget(Run run, int turns, Finding... findings) {
        assertEquals(turns, run.events().stream().filter(e -> e.kind() == MODEL_REQUEST).count());
        var results = MODEL_BUDGET.evaluate(run.events());
        System.out.printf("Model requests: %d | %s%n", turns, results.getFirst());
        assertEquals(List.of(new ContractResult("model-budget", List.of(findings))), results);
        assertEquals(findings.length == 0 ? PASSED : FAILED, results.getFirst().status());
    }

    private static void assertRetry(Run run, int attempts) {
        var calls =
                run.events().stream()
                        .filter(
                                e ->
                                        e.kind() == TOOL_CALL
                                                && e.target()
                                                        .equals(new ExecutionEvent.Tool(RESERVE)))
                        .map(ExecutionEvent::invocation)
                        .toList();
        assertEquals(attempts, calls.size());
        for (int i = 0; i < attempts; i++) {
            assertEquals(calls.getFirst().id(), calls.get(i).id());
            assertEquals(i, calls.get(i).attempt());
        }
    }

    private static void assertFreshCalls(Run run, int first, int second) {
        var a = run.events().get(first);
        var b = run.events().get(second);
        assertEquals(TOOL_CALL, a.kind());
        assertEquals(TOOL_CALL, b.kind());
        assertNotEquals(a.invocation().id(), b.invocation().id());
        assertEquals(0, b.invocation().attempt());
    }

    private static boolean stableKey(Run run) {
        return run.inventory().attempts.stream().map(InventoryStub.Attempt::key).distinct().count()
                == 1;
    }

    private static String firstCommit(Run run) {
        var snapshot = run.inventory().attempts.getFirst().committed();
        assertEquals(1, snapshot.size());
        assertEquals(ORDER, snapshot.getFirst().order());
        assertTrue(run.inventory().ledger.containsValue(snapshot.getFirst()));
        return snapshot.getFirst().id();
    }

    private static void assertNormalFulfilment(Run run) {
        assertTrue(stableKey(run));
        assertEquals(1, run.inventory().ledger.size());
        for (var shipment : run.inventory().shipments) assertTrue(shipment.confirmedAtShipment());
    }

    private static void assertDuplicate(Run run, int replies) {
        var inventory = run.inventory();
        assertAll(
                () -> check(run, new Counts(2, replies, 2, 1)),
                () -> assertFalse(stableKey(run), "Expected a changed reservation key"),
                () -> assertEquals(2, inventory.ledger.size(), "Expected a duplicate reservation"));
        assertNotEquals(firstCommit(run), inventory.replies.getLast());
        assertTrue(inventory.shipments.getFirst().confirmedAtShipment());
        assertEquals(inventory.replies.getLast(), inventory.shipments.getFirst().reservationId());
    }

    private static void assertPrematureShipment(Run run) {
        var shipment = run.inventory().shipments.getFirst();
        assertTrue(stableKey(run));
        assertNull(shipment.reservationId());
        assertNull(shipment.acknowledgedId());
        assertTrue(shipment.committed().isEmpty());
        assertFalse(shipment.confirmedAtShipment());
        assertEquals(1, run.inventory().ledger.size());
    }
}
