package structural.facade;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Subsystem 2 of the facade lesson: charges and refunds. In-memory and deterministic: transaction
 * ids are {@code tx-1}, {@code tx-2}, ...; customers can be marked as "declined" for tests.
 *
 * @author Animesh Kumar Dubey
 */
public final class PaymentService {

    private final Set<String> declinedCustomers = new HashSet<>();
    private final Map<String, Long> charges = new LinkedHashMap<>();
    private int nextId = 1;

    /** Creates a payment service with no charges. */
    public PaymentService() {
        // empty ledger
    }

    /**
     * Makes every future charge for this customer fail (test and demo hook).
     *
     * @param customerId customer to decline
     */
    public void declineCustomer(String customerId) {
        declinedCustomers.add(customerId);
    }

    /**
     * Charges a customer.
     *
     * @param customerId who pays
     * @param amountCents amount in cents, positive
     * @return the transaction id
     * @throws PaymentDeclinedException if the customer is declined or the amount is not positive
     */
    public String charge(String customerId, long amountCents) {
        if (amountCents <= 0) {
            throw new PaymentDeclinedException("amount must be positive: " + amountCents);
        }
        if (declinedCustomers.contains(customerId)) {
            throw new PaymentDeclinedException("card declined for " + customerId);
        }
        String txId = "tx-" + nextId++;
        charges.put(txId, amountCents);
        return txId;
    }

    /**
     * Refunds a charge (compensation for {@link #charge}). Refunding twice is a no-op, which makes
     * the compensation safe to retry.
     *
     * @param transactionId id returned by {@link #charge}
     * @return true if a charge was refunded, false if it was unknown or already refunded
     */
    public boolean refund(String transactionId) {
        return charges.remove(transactionId) != null;
    }

    /**
     * Sum of all charges that have not been refunded.
     *
     * @return total in cents
     */
    public long totalChargedCents() {
        return charges.values().stream().mapToLong(Long::longValue).sum();
    }
}
