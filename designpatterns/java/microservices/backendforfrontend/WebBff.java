package microservices.backendforfrontend;

import java.util.ArrayList;
import java.util.List;

/**
 * Backend for the website: full details, bigger numbered pages, and related items aggregated
 * server-side so the browser makes one request per page instead of one per product.
 *
 * @author Animesh Kumar Dubey
 */
public final class WebBff {

    /** Default page size: a desktop grid shows more products at once. */
    public static final int DEFAULT_PAGE_SIZE = 4;
    /** Default number of related items on a product page. */
    public static final int DEFAULT_RELATED_LIMIT = 3;

    private final CatalogService catalog;
    private final int pageSize;
    private final int relatedLimit;

    /**
     * Creates the BFF with the default page size and related limit.
     *
     * @param catalog the domain service
     */
    public WebBff(CatalogService catalog) {
        this(catalog, DEFAULT_PAGE_SIZE, DEFAULT_RELATED_LIMIT);
    }

    /**
     * Creates the BFF.
     *
     * @param catalog the domain service
     * @param pageSize products per page, at least 1
     * @param relatedLimit maximum related items per product page
     * @throws IllegalArgumentException if {@code pageSize < 1} or {@code relatedLimit < 0}
     */
    public WebBff(CatalogService catalog, int pageSize, int relatedLimit) {
        if (pageSize < 1 || relatedLimit < 0) {
            throw new IllegalArgumentException("pageSize must be >= 1 and relatedLimit >= 0");
        }
        this.catalog = catalog;
        this.pageSize = pageSize;
        this.relatedLimit = relatedLimit;
    }

    private static WebProductView view(Product p) {
        return new WebProductView(p.id(), p.name(), p.description(), p.priceCents(), p.imageUrl(), p.category(),
                p.stock() > 0);
    }

    /**
     * One numbered page. A page past the end is empty.
     *
     * @param page 1-based page number
     * @return the views and the pager numbers
     * @throws InvalidPageException if {@code page < 1}
     */
    public WebProductPage productList(int page) {
        if (page < 1) {
            throw new InvalidPageException("pages start at 1, got " + page);
        }
        List<WebProductView> views = new ArrayList<>();
        for (Product p : catalog.listProducts((page - 1L) * pageSize, pageSize)) {
            views.add(view(p));
        }
        int total = catalog.count();
        int totalPages = (total + pageSize - 1) / pageSize; // integer ceil
        return new WebProductPage(views, page, pageSize, total, totalPages);
    }

    /**
     * The product page with related items included.
     *
     * @param id product id
     * @return the full detail view
     * @throws UnknownProductException if no product has this id
     */
    public WebProductDetail productDetail(String id) {
        WebProductView v = view(catalog.getProduct(id));
        List<RelatedItem> related = new ArrayList<>();
        for (Product r : catalog.relatedProducts(id, relatedLimit)) {
            related.add(new RelatedItem(r.id(), r.name(), r.priceCents()));
        }
        return new WebProductDetail(v.id(), v.name(), v.description(), v.priceCents(), v.imageUrl(), v.category(),
                v.inStock(), related);
    }
}
