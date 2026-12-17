package microservices.cqrs;

/**
 * Something that happened in the catalogue, recorded by {@link CatalogWriteModel}. Positions are
 * 1, 2, 3, ... in the order the events were recorded.
 *
 * @author Animesh Kumar Dubey
 */
public sealed interface CatalogEvent permits ProductCreated, PriceChanged, StockAdjusted {

    /**
     * Position in the write model's log.
     *
     * @return the 1-based position
     */
    long position();

    /**
     * The product the event is about.
     *
     * @return the sku
     */
    String sku();
}
