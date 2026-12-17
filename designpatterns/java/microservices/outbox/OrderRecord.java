package microservices.outbox;

/**
 * The business row saved by the order service.
 *
 * @param orderId order id
 * @param customerId customer id
 * @param totalCents order total in cents
 *
 * @author Animesh Kumar Dubey
 */
public record OrderRecord(String orderId, String customerId, long totalCents) {
}
