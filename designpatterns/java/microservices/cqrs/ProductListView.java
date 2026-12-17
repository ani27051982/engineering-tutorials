package microservices.cqrs;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The query side of CQRS: product rows grouped by category, shaped for the list screen.
 *
 * <p>It changes only through {@link #apply(CatalogEvent)} and never reads the write model's state.
 * The checkpoint remembers the last applied position so the projector knows where to continue.
 *
 * @author Animesh Kumar Dubey
 */
public final class ProductListView {

    // category -> (sku -> row). TreeMaps keep both levels sorted, which is the order the queries
    // return, so no query has to sort.
    private final Map<String, TreeMap<String, ProductRow>> byCategory = new TreeMap<>();
    private final Map<String, String> categoryOf = new HashMap<>();
    private long checkpoint;

    /** Creates an empty view that has applied nothing. */
    public ProductListView() {
        // empty
    }

    /**
     * Folds one event into the view and moves the checkpoint to its position.
     *
     * @param event the event
     */
    public void apply(CatalogEvent event) {
        switch (event) {
            case ProductCreated e -> {
                categoryOf.put(e.sku(), e.category());
                byCategory.computeIfAbsent(e.category(), c -> new TreeMap<>())
                        .put(e.sku(), new ProductRow(e.sku(), e.name(), e.priceCents(), false));
            }
            case PriceChanged e -> {
                ProductRow old = row(e.sku());
                put(new ProductRow(old.sku(), old.name(), e.priceCents(), old.inStock()));
            }
            case StockAdjusted e -> {
                ProductRow old = row(e.sku());
                put(new ProductRow(old.sku(), old.name(), old.priceCents(), e.quantity() > 0));
            }
        }
        checkpoint = event.position();
    }

    /**
     * Rows of a category sorted by sku.
     *
     * @param category category
     * @return the rows; empty for an unknown category
     */
    public List<ProductRow> listCategory(String category) {
        TreeMap<String, ProductRow> rows = byCategory.get(category);
        return rows == null ? List.of() : List.copyOf(rows.values());
    }

    /**
     * Every category with at least one product, sorted.
     *
     * @return category names
     */
    public List<String> categories() {
        return new ArrayList<>(byCategory.keySet());
    }

    /**
     * Position of the last applied event.
     *
     * @return the checkpoint, 0 before the first event
     */
    public long checkpoint() {
        return checkpoint;
    }

    private ProductRow row(String sku) {
        return byCategory.get(categoryOf.get(sku)).get(sku);
    }

    private void put(ProductRow row) {
        byCategory.get(categoryOf.get(row.sku())).put(row.sku(), row);
    }
}
