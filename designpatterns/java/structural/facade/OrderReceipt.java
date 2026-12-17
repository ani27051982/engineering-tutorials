package structural.facade;

/**
 * What a successful {@link OrderFacade#placeOrder} returns.
 *
 * @param orderId generated order id
 * @param transactionId payment transaction id
 * @param trackingNumber shipment tracking number
 * @param totalCents amount charged in cents
 *
 * @author Animesh Kumar Dubey
 */
public record OrderReceipt(String orderId, String transactionId, String trackingNumber, long totalCents) {
}
