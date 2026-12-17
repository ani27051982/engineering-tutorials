package microservices.databaseperservice;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Owns customers and their credit: the customer half of the Database per Service pattern.
 *
 * <p>The map below is this service's database. It is private and no method hands it out, so the
 * only way for another service to learn about credit is the public API: {@link #availableCredit},
 * {@link #reserveCredit} and {@link #releaseCredit}. That is what lets the customer team change
 * how credit is stored (or add rules) without breaking anybody.
 *
 * @author Animesh Kumar Dubey
 */
public final class CustomerService {

    /** A row of the private table. Never leaves this class. */
    private static final class CustomerRow {
        private final long creditLimitCents;
        // order id -> reserved amount. Keyed by order so a reservation is released exactly once.
        private final Map<String, Long> reservations = new LinkedHashMap<>();

        private CustomerRow(long creditLimitCents) {
            this.creditLimitCents = creditLimitCents;
        }

        private long available() {
            return creditLimitCents - reservations.values().stream().mapToLong(Long::longValue).sum();
        }
    }

    private final Map<String, CustomerRow> customers = new HashMap<>();

    /** Creates a service with an empty private store. */
    public CustomerService() {
        // nothing registered yet
    }

    /**
     * Adds a customer.
     *
     * @param customerId customer id
     * @param creditLimitCents credit limit in cents; 0 is allowed
     * @throws IllegalArgumentException if the id is taken or the limit is negative
     */
    public void registerCustomer(String customerId, long creditLimitCents) {
        if (customers.containsKey(customerId)) {
            throw new IllegalArgumentException("customer " + customerId + " already exists");
        }
        if (creditLimitCents < 0) {
            throw new IllegalArgumentException("credit limit must not be negative");
        }
        customers.put(customerId, new CustomerRow(creditLimitCents));
    }

    /**
     * Credit limit minus everything reserved.
     *
     * @param customerId customer id
     * @return available credit in cents
     * @throws UnknownCustomerException if the customer does not exist
     */
    public long availableCredit(String customerId) {
        return row(customerId).available();
    }

    /**
     * Reserves credit for an order. Reserving exactly the available credit is allowed.
     *
     * @param customerId customer id
     * @param orderId the order the reservation belongs to
     * @param amountCents amount in cents
     * @throws UnknownCustomerException if the customer does not exist
     * @throws IllegalArgumentException if the amount is not positive or the order already holds a
     *     reservation
     * @throws CreditLimitExceededException if the amount is more than the available credit
     */
    public void reserveCredit(String customerId, String orderId, long amountCents) {
        CustomerRow row = row(customerId);
        if (amountCents <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        if (row.reservations.containsKey(orderId)) {
            throw new IllegalArgumentException("order " + orderId + " already holds a reservation");
        }
        long available = row.available();
        if (amountCents > available) {
            throw new CreditLimitExceededException(
                    "customer " + customerId + ": " + amountCents + " requested, " + available + " available");
        }
        row.reservations.put(orderId, amountCents);
    }

    /**
     * Releases the reservation of an order. Idempotent on purpose: a caller that retries after a
     * timeout must not free the credit twice, so the second call just returns false.
     *
     * @param customerId customer id
     * @param orderId order id
     * @return true if a reservation was released
     * @throws UnknownCustomerException if the customer does not exist
     */
    public boolean releaseCredit(String customerId, String orderId) {
        return row(customerId).reservations.remove(orderId) != null;
    }

    private CustomerRow row(String customerId) {
        CustomerRow row = customers.get(customerId);
        if (row == null) {
            throw new UnknownCustomerException("unknown customer " + customerId);
        }
        return row;
    }
}
