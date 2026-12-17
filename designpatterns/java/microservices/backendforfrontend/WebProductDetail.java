package microservices.backendforfrontend;

import java.util.List;

/**
 * The full product page, with related items already included (no extra round trips).
 *
 * @param id product id
 * @param name display name
 * @param description long text
 * @param priceCents price in cents
 * @param imageUrl full-size image
 * @param category category
 * @param inStock whether at least one unit is in stock
 * @param related up to {@code relatedLimit} products of the same category
 *
 * @author Animesh Kumar Dubey
 */
public record WebProductDetail(String id, String name, String description, long priceCents, String imageUrl,
                               String category, boolean inStock, List<RelatedItem> related) {

    /**
     * Copies the related items.
     *
     * @param id product id
     * @param name display name
     * @param description long text
     * @param priceCents price in cents
     * @param imageUrl full-size image
     * @param category category
     * @param inStock in stock
     * @param related related items
     */
    public WebProductDetail {
        related = List.copyOf(related);
    }
}
