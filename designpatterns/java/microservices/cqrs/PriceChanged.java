package microservices.cqrs;

/**
 * A product's price was set.
 *
 * @param position log position
 * @param sku product id
 * @param priceCents new price in cents
 *
 * @author Animesh Kumar Dubey
 */
public record PriceChanged(long position, String sku, long priceCents) implements CatalogEvent {
}
