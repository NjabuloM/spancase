package example.fulfilment;

import static example.fulfilment.FulfilmentAgent.*;

import java.util.*;

/** An in-memory service with a ledger that survives lost replies. */
final class InventoryStub {
    enum Outcome {
        FAIL_BEFORE_COMMIT,
        LOSE_REPLY,
        SUCCESS
    }

    record Reservation(Order order, String id) {}

    record Attempt(UUID key, Order order, Outcome outcome, List<Reservation> committed) {}

    record Shipment(
            Order order, String reservationId, String acknowledgedId, List<Reservation> committed) {
        boolean confirmedAtShipment() {
            return reservationId != null
                    && reservationId.equals(acknowledgedId)
                    && committed.contains(new Reservation(order, reservationId));
        }
    }

    private final Queue<Outcome> script;
    final Map<UUID, Reservation> ledger = new LinkedHashMap<>();
    final List<Attempt> attempts = new ArrayList<>();
    final List<String> replies = new ArrayList<>();
    final List<Shipment> shipments = new ArrayList<>();

    InventoryStub(Outcome... outcomes) {
        script = new ArrayDeque<>(List.of(outcomes));
    }

    String reserve(Order order, UUID key) {
        var existing = ledger.get(key);
        if (existing != null && !existing.order().equals(order)) {
            throw new IllegalArgumentException("Conflicting reservation request");
        }
        var outcome = script.remove();
        if (outcome != Outcome.FAIL_BEFORE_COMMIT && existing == null) {
            ledger.put(key, new Reservation(order, "reservation-" + (ledger.size() + 1)));
        }
        attempts.add(new Attempt(key, order, outcome, List.copyOf(ledger.values())));
        if (outcome != Outcome.SUCCESS) throw new ReservationTimeout();
        return ledger.get(key).id();
    }

    void ship(Order order, String id) {
        // Snapshot both sides now. Later acknowledgements cannot legitimise this shipment.
        shipments.add(
                new Shipment(
                        order,
                        id,
                        replies.isEmpty() ? null : replies.getLast(),
                        List.copyOf(ledger.values())));
    }
}
