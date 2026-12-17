package microservices.backendforfrontend;

import java.util.List;

/**
 * A page for infinite scroll.
 *
 * @param items product cards
 * @param nextPage the next page number, or null at the end
 *
 * @author Animesh Kumar Dubey
 */
public record MobileProductPage(List<MobileProductCard> items, Integer nextPage) {

    /**
     * Copies the items.
     *
     * @param items product cards
     * @param nextPage next page or null
     */
    public MobileProductPage {
        items = List.copyOf(items);
    }
}
