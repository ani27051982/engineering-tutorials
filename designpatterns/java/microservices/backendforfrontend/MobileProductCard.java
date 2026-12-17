package microservices.backendforfrontend;

/**
 * A list row on a phone: four fields and a thumbnail.
 *
 * @param id product id
 * @param name display name
 * @param priceCents price in cents
 * @param thumbnailUrl small image
 *
 * @author Animesh Kumar Dubey
 */
public record MobileProductCard(String id, String name, long priceCents, String thumbnailUrl) {
}
