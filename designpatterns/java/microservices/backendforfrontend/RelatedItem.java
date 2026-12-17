package microservices.backendforfrontend;

/**
 * A small card for the "you may also like" strip.
 *
 * @param id product id
 * @param name display name
 * @param priceCents price in cents
 */
public record RelatedItem(String id, String name, long priceCents) {
}
