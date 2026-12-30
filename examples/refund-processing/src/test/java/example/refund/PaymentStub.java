package example.refund;

import example.refund.RefundAgent.Refund;
import java.util.*;

/** One merchant's in-memory payment service. The caller owns the eligibility decision. */
final class PaymentStub implements RefundAgent.Payments {
    record Entry(Refund refund, String receipt) {}

    final List<UUID> attempts = new ArrayList<>();
    final List<String> receipts = new ArrayList<>();
    final Map<UUID, Entry> ledger = new LinkedHashMap<>();

    @Override
    public String issue(UUID key, Refund refund) {
        attempts.add(key);
        var entry = ledger.get(key);
        if (entry == null) {
            entry = new Entry(refund, "receipt-" + (ledger.size() + 1));
            ledger.put(key, entry);
        } else if (!entry.refund().equals(refund)) {
            throw new IllegalArgumentException("Conflicting refund request");
        }
        receipts.add(entry.receipt());
        return entry.receipt();
    }
}
