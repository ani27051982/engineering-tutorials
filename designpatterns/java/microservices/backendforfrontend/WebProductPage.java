package microservices.backendforfrontend;

import java.util.List;

/**
 * A numbered page, as a desktop pager needs it.
 *
 * @param items product views
 * @param page this page number (1-based)
 * @param pageSize products per page
 * @param totalItems products in the catalog
 * @param totalPages ceil(totalItems / pageSize)
 *
 * @author Animesh Kumar Dubey
 */
public record WebProductPage(List<WebProductView> items, int page, int pageSize, int totalItems, int totalPages) {

    /**
     * Copies the items.
     *
     * @param items product views
     * @param page page number
     * @param pageSize page size
     * @param totalItems total products
     * @param totalPages total pages
     */
    public WebProductPage {
        items = List.copyOf(items);
    }
}
