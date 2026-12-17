package microservices.cqrs;

/**
 * Stock changed by {@code delta}.
 *
 * @param position log position
 * @param sku product id
 * @param delta the change
 * @param quantity the stock level after the change, so readers need no arithmetic
 *
 * @author Animesh Kumar Dubey
 */
public record StockAdjusted(long position, String sku, long delta, long quantity) implements CatalogEvent {
}
