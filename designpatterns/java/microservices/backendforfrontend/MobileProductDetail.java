package microservices.backendforfrontend;

/**
 * The product screen on a phone. {@code inStock} is derived; the stock count stays private.
 *
 * @param id product id
 * @param name display name
 * @param priceCents price in cents
 * @param thumbnailUrl small image
 * @param inStock whether at least one unit is in stock
 *
 * @author Animesh Kumar Dubey
 */
public record MobileProductDetail(String id, String name, long priceCents, String thumbnailUrl, boolean inStock) {
}
