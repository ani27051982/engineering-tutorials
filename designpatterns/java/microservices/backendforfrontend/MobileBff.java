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
        long offset = (page - 1L) * pageSize; // long: an int would wrap for a huge page number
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

    /**
     * Runnable demo of the Backend for Frontend lesson: one general catalog service, two BFFs that
     * shape it for their client. The mobile BFF returns small pages of slim cards with thumbnails
     * and a {@code nextPage} cursor; the web BFF returns bigger pages with totals and full details
     * plus related products. An invalid page and an unknown product are rejected.
     *
     * <p>Run from {@code designpatterns/java}:
     * {@code make run CLASS=microservices.backendforfrontend.MobileBff}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Backend for Frontend: MobileBff and WebBff ==");
        CatalogService catalog = new CatalogService(List.of(
                new Product("p1", "Trail Shoe", "Light trail shoe", 8999, "https://img.example/p1.jpg", "shoes", 12, 640),
                new Product("p2", "Road Shoe", "Cushioned road shoe", 7999, "https://img.example/p2.jpg", "shoes", 0, 580),
                new Product("p3", "Running Sock", "Merino blend", 1299, "https://img.example/p3.jpg", "socks", 40, 60)));
        MobileBff mobile = new MobileBff(catalog);
        // Mobile: few fields, small payloads, cursor-style paging.
        MobileProductPage page1 = mobile.productList(1);
        System.out.println("mobile productList(1) -> " + page1.items().size() + " cards, nextPage=" + page1.nextPage());
        System.out.println("  first card -> " + page1.items().get(0));
        MobileProductPage page2 = mobile.productList(2);
        System.out.println("mobile productList(2) -> " + page2.items().size() + " card, nextPage=" + page2.nextPage());
        System.out.println("mobile productDetail(p2) -> " + mobile.productDetail("p2"));

        WebBff web = new WebBff(catalog);
        // Web: one big page with totals, and full detail with related products.
        WebProductPage webPage = web.productList(1);
        System.out.println("web productList(1) -> " + webPage.items().size() + " views, totalItems="
                + webPage.totalItems() + ", totalPages=" + webPage.totalPages());
        WebProductDetail detail = web.productDetail("p1");
        System.out.println("web productDetail(p1) -> " + detail.name() + ", " + detail.description() + ", related "
                + detail.related());
        try {
            mobile.productList(0);
        } catch (InvalidPageException e) {
            System.out.println("mobile productList(0) -> error: " + e.getMessage());
        }
        try {
            web.productDetail("p9");
        } catch (UnknownProductException e) {
            System.out.println("web productDetail(p9) -> error: " + e.getMessage());
        }
    }
}
