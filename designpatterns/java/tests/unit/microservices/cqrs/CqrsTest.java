package unit.microservices.cqrs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import microservices.cqrs.CatalogEvent;
import microservices.cqrs.CatalogProjector;
import microservices.cqrs.CatalogWriteModel;
import microservices.cqrs.CommandRejectedException;
import microservices.cqrs.PriceChanged;
import microservices.cqrs.ProductCreated;
import microservices.cqrs.ProductListView;
import microservices.cqrs.ProductRow;
import microservices.cqrs.StockAdjusted;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for Cqrs.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CqrsTest {

    private final CatalogWriteModel write = new CatalogWriteModel();
    private final ProductListView view = new ProductListView();
    private final CatalogProjector projector = new CatalogProjector(write, view);

    @Test
    void commandsRecordEventsWithPositions() {
        write.createProduct("p1", "Mug", "kitchen", 1200);
        write.changePrice("p1", 999);
        write.adjustStock("p1", 4);
        write.adjustStock("p1", -1);
        List<CatalogEvent> expected = List.of(new ProductCreated(1, "p1", "Mug", "kitchen", 1200),
                new PriceChanged(2, "p1", 999), new StockAdjusted(3, "p1", 4, 4), new StockAdjusted(4, "p1", -1, 3));
        assertEquals(expected, write.eventsAfter(0));
        assertEquals(List.of(new StockAdjusted(4, "p1", -1, 3)), write.eventsAfter(3));
        assertEquals(4, write.lastPosition());
    }

    @Test
    void readSideIsStaleUntilProjected() {
        write.createProduct("p1", "Mug", "kitchen", 1200);
        assertTrue(view.listCategory("kitchen").isEmpty());
        assertEquals(1, projector.lag());
        assertEquals(1, projector.project());
        assertEquals(List.of(new ProductRow("p1", "Mug", 1200, false)), view.listCategory("kitchen"));
        write.adjustStock("p1", 2);
        assertFalse(view.listCategory("kitchen").get(0).inStock());
        projector.project();
        assertTrue(view.listCategory("kitchen").get(0).inStock());
        assertEquals(0, projector.lag());
    }

    @Test
    void rowsAreSortedBySkuWithinACategory() {
        write.createProduct("b", "Pan", "kitchen", 1);
        write.createProduct("a", "Bowl", "kitchen", 2);
        write.createProduct("c", "Lamp", "living", 3);
        projector.project();
        assertEquals(List.of("a", "b"), view.listCategory("kitchen").stream().map(ProductRow::sku).toList());
        assertEquals(List.of("kitchen", "living"), view.categories());
        assertTrue(view.listCategory("garden").isEmpty());
    }

    @Test
    void createProductValidation() {
        assertThrows(CommandRejectedException.class, () -> write.createProduct("", "Mug", "k", 1));
        assertThrows(CommandRejectedException.class, () -> write.createProduct("p", "", "k", 1));
        assertThrows(CommandRejectedException.class, () -> write.createProduct("p", "Mug", "", 1));
        assertThrows(CommandRejectedException.class, () -> write.createProduct("p", "Mug", "k", 0));
        write.createProduct("p", "Mug", "k", 1);
        assertThrows(CommandRejectedException.class, () -> write.createProduct("p", "Cup", "k", 1));
        assertEquals(1, write.lastPosition());
    }

    @Test
    void priceAndStockRules() {
        write.createProduct("p1", "Mug", "kitchen", 1200);
        assertThrows(CommandRejectedException.class, () -> write.changePrice("nope", 100));
        assertThrows(CommandRejectedException.class, () -> write.changePrice("p1", 0));
        assertThrows(CommandRejectedException.class, () -> write.adjustStock("nope", 1));
        assertThrows(CommandRejectedException.class, () -> write.adjustStock("p1", 0));
        assertThrows(CommandRejectedException.class, () -> write.adjustStock("p1", -1));
        write.adjustStock("p1", 2);
        write.adjustStock("p1", -2); // exactly zero is fine
        write.changePrice("p1", 1200); // same price is recorded
        assertEquals(4, write.lastPosition());
    }

    @Test
    void aFreshViewRebuildsFromTheLog() {
        write.createProduct("p1", "Mug", "kitchen", 1200);
        write.changePrice("p1", 900);
        projector.project();
        ProductListView fresh = new ProductListView();
        assertEquals(2, new CatalogProjector(write, fresh).project());
        assertEquals(view.listCategory("kitchen"), fresh.listCategory("kitchen"));
    }
}
