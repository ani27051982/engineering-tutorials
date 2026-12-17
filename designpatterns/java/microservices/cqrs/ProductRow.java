package microservices.cqrs;

/**
 * One line of the product list, ready to display.
 *
 * @param sku product id
 * @param name display name
 * @param priceCents price in cents
 * @param inStock whether at least one item is in stock
 *
 * @author Animesh Kumar Dubey
 */
public record ProductRow(String sku, String name, long priceCents, boolean inStock) {
}
