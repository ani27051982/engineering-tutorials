package unit.microservices.backendforfrontend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import microservices.backendforfrontend.CatalogService;
import microservices.backendforfrontend.InvalidPageException;
import microservices.backendforfrontend.MobileBff;
import microservices.backendforfrontend.MobileProductCard;
import microservices.backendforfrontend.MobileProductPage;
import microservices.backendforfrontend.Product;
import microservices.backendforfrontend.RelatedItem;
import microservices.backendforfrontend.UnknownProductException;
import microservices.backendforfrontend.WebBff;
import microservices.backendforfrontend.WebProductPage;
import microservices.backendforfrontend.WebProductView;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for BackendForFrontend.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BackendForFrontendTest {

    private static Product product(String id, String category, int stock) {
        return new Product(id, "Name " + id, "About " + id, 1000, "https://img/" + id + ".jpg", category, stock, 500);
    }

    private final CatalogService catalog = new CatalogService(List.of(product("p1", "shoes", 1),
            product("p2", "shoes", 0), product("p3", "hats", 1), product("p4", "shoes", 1),
            product("p5", "shoes", 1), product("p6", "shoes", 1)));

    @Test
    void mobileCardsHaveFourFieldsAndAThumbnail() {
        MobileProductPage page = new MobileBff(catalog).productList(1);
        assertEquals(List.of("p1", "p2"), page.items().stream().map(MobileProductCard::id).toList());
        assertEquals(2, page.nextPage());
        assertEquals(4, MobileProductCard.class.getRecordComponents().length);
        assertEquals("https://img/p1.jpg?w=200", page.items().get(0).thumbnailUrl());
    }

    @Test
    void mobileLastPageHasNoNextPage() {
        MobileBff bff = new MobileBff(catalog);
        assertNull(bff.productList(3).nextPage());
        assertTrue(bff.productList(9).items().isEmpty());
    }

    @Test
    void mobileDetailHidesTheStockCount() {
        assertFalse(new MobileBff(catalog).productDetail("p2").inStock());
    }

    @Test
    void webPageHasPageNumbersAndFullViews() {
        WebProductPage page = new WebBff(catalog).productList(2);
        assertEquals(List.of("p5", "p6"), page.items().stream().map(WebProductView::id).toList());
        assertEquals(List.of(2, 4, 6, 2), List.of(page.page(), page.pageSize(), page.totalItems(), page.totalPages()));
        assertEquals("About p5", page.items().get(0).description());
    }

    @Test
    void webDetailIncludesRelatedItemsOfTheSameCategory() {
        List<RelatedItem> related = new WebBff(catalog, 4, 2).productDetail("p4").related();
        assertEquals(List.of("p1", "p2"), related.stream().map(RelatedItem::id).toList());
        assertTrue(new WebBff(catalog).productDetail("p3").related().isEmpty());
    }

    @Test
    void pageSizesArePerClientAndValidated() {
        assertEquals(5, new MobileBff(catalog, 5).productList(1).items().size());
        assertEquals(1, new WebBff(catalog, 6, 3).productList(1).totalPages());
        assertThrows(IllegalArgumentException.class, () -> new MobileBff(catalog, 0));
        assertThrows(IllegalArgumentException.class, () -> new WebBff(catalog, 0, 3));
    }

    @Test
    void pageBelowOneIsAnError() {
        assertThrows(InvalidPageException.class, () -> new MobileBff(catalog).productList(0));
        assertThrows(InvalidPageException.class, () -> new WebBff(catalog).productList(-1));
    }

    @Test
    void unknownProductIsAnError() {
        assertThrows(UnknownProductException.class, () -> new MobileBff(catalog).productDetail("nope"));
        assertThrows(UnknownProductException.class, () -> new WebBff(catalog).productDetail("nope"));
    }

    @Test
    void oneGeneralApiFitsNeitherClient() {
        // Mobile through the general API would download every Product field it never shows.
        assertTrue(MobileProductCard.class.getRecordComponents().length
                < Product.class.getRecordComponents().length);
        // Web through the general API: one list call plus one related call per product shown.
        int browserCalls = 1 + catalog.listProducts(0, WebBff.DEFAULT_PAGE_SIZE).size();
        assertEquals(5, browserCalls); // the web BFF makes them server-side; the browser makes one
    }
}
