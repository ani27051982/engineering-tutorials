package microservices.apicomposition;

/**
 * One line of an order.
 *
 * @param sku product sku
 * @param quantity how many
 * @param unitPriceCents price of one, in cents
 *
 * @author Animesh Kumar Dubey
 */
public record OrderLine(String sku, int quantity, long unitPriceCents) {
}
