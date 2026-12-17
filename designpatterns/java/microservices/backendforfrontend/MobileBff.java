package microservices.backendforfrontend;

import java.util.ArrayList;
import java.util.List;

/**
 * Backend for the mobile app: lean payloads, small pages, thumbnails, and a "next page" pointer
 * for infinite scroll. It only selects and reshapes what {@link CatalogService} returns; domain
 * logic stays in the domain service.
 *
 * @author Animesh Kumar Dubey
 */
public final class MobileBff {

    /** Default page size: phones show few rows at a time. */
    public static final int DEFAULT_PAGE_SIZE = 2;

    private final CatalogService catalog;
    private final int pageSize;

    /**
     * Creates the BFF with {@link #DEFAULT_PAGE_SIZE}.
     *
     * @param catalog the domain service
     */
    public MobileBff(CatalogService catalog) {
        this(catalog, DEFAULT_PAGE_SIZE);
    }

    /**
     * Creates the BFF.
     *
     * @param catalog the domain service
     * @param pageSize products per page, at least 1
     * @throws IllegalArgumentException if {@code pageSize < 1}
     */
    public MobileBff(CatalogService catalog, int pageSize) {
        if (pageSize < 1) {
            throw new IllegalArgumentException("pageSize must be >= 1");
        }
        this.catalog = catalog;
        this.pageSize = pageSize;
    }

    /**
     * The 200-pixel rendition of an image (an image CDN resizes on the fly).
     *
     * @param imageUrl full-size image
     * @return thumbnail URL
     */
    public static String thumbnailUrl(String imageUrl) {
        return imageUrl + "?w=200";
    }

    /**
     * One page of product cards. A page past the end is empty.
     *
     * @param page 1-based page number
     * @return the cards and the next page number (null at the end)
     * @throws InvalidPageException if {@code page < 1}
     */
    public MobileProductPage productList(int page) {
        if (page < 1) {
            throw new InvalidPageException("pages start at 1, got " + page);
        }
        int offset = (page - 1) * pageSize;
        List<MobileProductCard> cards = new ArrayList<>();
        for (Product p : catalog.listProducts(offset, pageSize)) {
            cards.add(new MobileProductCard(p.id(), p.name(), p.priceCents(), thumbnailUrl(p.imageUrl())));
        }
        // Compare with the catalog size, not "this page is full": a full last page has no next page.
        boolean more = offset + pageSize < catalog.count();
        return new MobileProductPage(cards, more ? page + 1 : null);
    }

    /**
     * The product screen.
     *
     * @param id product id
     * @return the lean detail view
     * @throws UnknownProductException if no product has this id
     */
    public MobileProductDetail productDetail(String id) {
        Product p = catalog.getProduct(id);
        return new MobileProductDetail(p.id(), p.name(), p.priceCents(), thumbnailUrl(p.imageUrl()), p.stock() > 0);
    }
}
