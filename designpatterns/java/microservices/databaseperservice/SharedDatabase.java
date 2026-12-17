package microservices.databaseperservice;

import java.util.HashMap;
import java.util.Map;

/**
 * Anti-pattern, kept for comparison: one database that every service reads and writes. This is
 * what Database per Service avoids; see {@link SharedDatabaseOrderService}.
 *
 * @author Animesh Kumar Dubey
 */
public final class SharedDatabase {

    /** A customer row, readable and writable by any service that has the database. */
    public static final class CustomerRow {
        private final long creditLimitCents;
        private long reservedCents;

        /**
         * Creates a row with nothing reserved.
         *
         * @param creditLimitCents credit limit in cents
         */
        public CustomerRow(long creditLimitCents) {
            this.creditLimitCents = creditLimitCents;
        }

        /**
         * The limit column.
         *
         * @return limit in cents
         */
        public long creditLimitCents() {
            return creditLimitCents;
        }

        /**
         * The reserved column.
         *
         * @return reserved cents
         */
        public long reservedCents() {
            return reservedCents;
        }

        /**
         * Overwrites the reserved column, as any service with the database can.
         *
         * @param reservedCents new value
         */
        public void setReservedCents(long reservedCents) {
            this.reservedCents = reservedCents;
        }
    }

    private final Map<String, CustomerRow> customers = new HashMap<>();
    private final Map<String, Long> orders = new HashMap<>();

    /** Creates empty tables. */
    public SharedDatabase() {
        // empty
    }

    /**
     * The customers table, handed to anyone who asks (that is the problem).
     *
     * @return the live table
     */
    public Map<String, CustomerRow> customers() {
        return customers;
    }

    /**
     * The orders table: order id to amount.
     *
     * @return the live table
     */
    public Map<String, Long> orders() {
        return orders;
    }

    /**
     * Whether more credit is reserved than the limit allows: a broken invariant.
     *
     * @param customerId customer id
     * @return true if over-committed
     */
    public boolean overCommitted(String customerId) {
        CustomerRow row = customers.get(customerId);
        return row.reservedCents() > row.creditLimitCents();
    }
}
