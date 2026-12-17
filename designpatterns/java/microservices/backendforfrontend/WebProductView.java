package microservices.backendforfrontend;

/**
 * A product as the website lists it.
 *
 * @param id product id
 * @param name display name
 * @param description long text
 * @param priceCents price in cents
 * @param imageUrl full-size image
 * @param category category
 * @param inStock whether at least one unit is in stock
 *
 * @author Animesh Kumar Dubey
 */
public record WebProductView(String id, String name, String description, long priceCents, String imageUrl,
                             String category, boolean inStock) {
}
