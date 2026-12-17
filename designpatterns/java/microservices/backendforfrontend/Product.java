package microservices.backendforfrontend;

/**
 * The domain model. {@code stock} and {@code weightGrams} are never sent to a client as-is.
 *
 * @param id product id
 * @param name display name
 * @param description long text
 * @param priceCents price in cents
 * @param imageUrl full-size image
 * @param category category used for related items
 * @param stock units in the warehouse
 * @param weightGrams shipping weight
 *
 * @author Animesh Kumar Dubey
 */
public record Product(String id, String name, String description, long priceCents, String imageUrl,
                      String category, int stock, int weightGrams) {
}
