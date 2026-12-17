package microservices.databaseperservice;

/**
 * An order as the order service stores it.
 *
 * @param orderId order id
 * @param customerId the customer it was placed for (an id only: the customer data stays in the
 *     customer service)
 * @param amountCents order total in cents
 * @param status current status
 *
 * @author Animesh Kumar Dubey
 */
public record Order(String orderId, String customerId, long amountCents, OrderStatus status) {

    /**
     * The same order with another status.
     *
     * @param newStatus the status
     * @return a copy
     */
    public Order withStatus(OrderStatus newStatus) {
        return new Order(orderId, customerId, amountCents, newStatus);
    }
}
