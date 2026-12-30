package example.refund;

import static example.refund.RefundAgent.*;
import static example.refund.RefundScenario.ORDER;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class PaymentStubTest {
    @Test
    void conflictingReusePreservesTheOriginalRefund() {
        var payments = new PaymentStub();
        var intent = newRefundIntent(ORDER, payments);
        var first = intent.get();
        var key = payments.attempts.getFirst();

        for (var conflict :
                List.of(
                        new Refund("order-42", "ZAR", 49_901),
                        new Refund("order-43", "ZAR", 49_900),
                        new Refund("order-42", "USD", 49_900))) {
            var error =
                    assertThrows(
                            IllegalArgumentException.class, () -> payments.issue(key, conflict));
            assertEquals("Conflicting refund request", error.getMessage());
        }
        assertEquals(1, payments.ledger.size());
        assertEquals(new PaymentStub.Entry(ORDER, first), payments.ledger.get(key));
        assertEquals(first, intent.get());
        assertEquals(List.of(first, first), payments.receipts);
    }

    @Test
    void separateIntentGetsItsOwnKey() {
        var payments = new PaymentStub();
        var first = newRefundIntent(ORDER, payments).get();
        var another = new Refund("order-43", "ZAR", 49_900);
        var second = newRefundIntent(another, payments).get();
        assertFalse(payments.attempts.getFirst().equals(payments.attempts.getLast()));
        assertNotEquals(first, second);
        assertEquals(2, payments.ledger.size());
    }
}
