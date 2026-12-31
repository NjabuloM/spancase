package example.fulfilment;

import static example.fulfilment.FulfilmentAgent.*;
import static example.fulfilment.FulfilmentScenario.ORDER;
import static example.fulfilment.InventoryStub.Outcome.SUCCESS;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class InventoryStubTest {
    @Test
    void conflictingReuseCannotReplaceTheOriginalReservation() {
        var inventory = new InventoryStub(SUCCESS, SUCCESS);
        var key = UUID.randomUUID();
        var id = inventory.reserve(ORDER, key);
        for (var conflict :
                List.of(
                        new Order("order-43", ORDER.item(), ORDER.quantity()),
                        new Order(ORDER.id(), "pen", ORDER.quantity()),
                        new Order(ORDER.id(), ORDER.item(), 3))) {
            var failure =
                    assertThrows(
                            IllegalArgumentException.class, () -> inventory.reserve(conflict, key));
            assertEquals("Conflicting reservation request", failure.getMessage());
        }
        assertEquals(id, inventory.reserve(ORDER, key));
        assertEquals(1, inventory.ledger.size());
        assertEquals(new InventoryStub.Reservation(ORDER, id), inventory.ledger.get(key));
    }
}
