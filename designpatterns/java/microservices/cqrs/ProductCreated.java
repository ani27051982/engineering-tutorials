package microservices.cqrs;

/**
 * A product was added; its stock starts at 0.
 *
 * @param position log position
 * @param sku product id
 * @param name display name
 * @param category category the read model groups by
 * @param priceCents price in cents
 *
 * @author Animesh Kumar Dubey
 */
public record ProductCreated(long position, String sku, String name, String category, long priceCents)
        implements CatalogEvent {
}
