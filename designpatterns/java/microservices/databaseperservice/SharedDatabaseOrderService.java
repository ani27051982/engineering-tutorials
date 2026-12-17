package microservices.databaseperservice;

/**
 * DO NOT COPY: an order service that reads the customer table directly.
 *
 * <p>It re-implements the credit rule from memory as "amount &lt;= limit" and forgets the credit
 * already reserved, so two orders that each fit the limit are both accepted. Nothing fails loudly;
 * the shared table just ends up over-committed, and the customer team cannot fix it because the
 * wrong rule lives in somebody else's code.
 *
 * @author Animesh Kumar Dubey
 */
public final class SharedDatabaseOrderService {

    private final SharedDatabase db;

    /**
     * Creates the service.
     *
     * @param db the shared database
     */
    public SharedDatabaseOrderService(SharedDatabase db) {
        this.db = db;
    }

    /**
     * Places an order by reading and writing the customer row directly.
     *
     * @param orderId order id
     * @param customerId customer id
     * @param amountCents amount in cents
     * @throws CreditLimitExceededException only if this single order exceeds the limit
     */
    public void placeOrder(String orderId, String customerId, long amountCents) {
        SharedDatabase.CustomerRow row = db.customers().get(customerId);
        if (amountCents > row.creditLimitCents()) { // the copied, outdated rule
            throw new CreditLimitExceededException(amountCents + " exceeds the limit");
        }
        row.setReservedCents(row.reservedCents() + amountCents); // a second writer to the column
        db.orders().put(orderId, amountCents);
    }
}
