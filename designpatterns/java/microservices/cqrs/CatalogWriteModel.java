package microservices.cqrs;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The command side of CQRS: validates catalogue commands against its own state and records what
 * happened as events in an append-only log.
 *
 * <p>Its state holds only what validation needs (price and stock per sku). Nobody queries it for
 * screens; that is the job of {@link ProductListView}. A refused command throws
 * {@link CommandRejectedException} before anything is recorded.
 *
 * @author Animesh Kumar Dubey
 */
public final class CatalogWriteModel {

    /** Write-side state per sku. */
    private static final class Product {
        private long stock;

        private Product() {
            // stock starts at 0; the price is only validated, never needed again here
        }
    }

    private final Map<String, Product> products = new HashMap<>();
    private final List<CatalogEvent> events = new ArrayList<>();

    /** Creates an empty catalogue. */
    public CatalogWriteModel() {
        // no products, no events
    }

    /**
     * Adds a product with stock 0.
     *
     * @param sku product id
     * @param name display name
     * @param category category
     * @param priceCents price in cents
     * @throws CommandRejectedException for an empty sku, name or category, a price &lt;= 0 or a
     *     known sku
     */
    public void createProduct(String sku, String name, String category, long priceCents) {
        if (sku.isEmpty() || name.isEmpty() || category.isEmpty()) {
            throw new CommandRejectedException("sku, name and category are required");
        }
        requirePositivePrice(priceCents);
        if (products.containsKey(sku)) {
            throw new CommandRejectedException("product " + sku + " already exists");
        }
        products.put(sku, new Product());
        events.add(new ProductCreated(nextPosition(), sku, name, category, priceCents));
    }

    /**
     * Sets a new price; the same price is accepted and recorded.
     *
     * @param sku product id
     * @param priceCents price in cents
     * @throws CommandRejectedException for an unknown sku or a price &lt;= 0
     */
    public void changePrice(String sku, long priceCents) {
        product(sku);
        requirePositivePrice(priceCents);
        events.add(new PriceChanged(nextPosition(), sku, priceCents));
    }

    /**
     * Adds (positive delta) or removes (negative delta) stock.
     *
     * @param sku product id
     * @param delta the change
     * @throws CommandRejectedException for an unknown sku, a delta of 0 or stock going below 0
     */
    public void adjustStock(String sku, long delta) {
        Product product = product(sku);
        if (delta == 0) {
            throw new CommandRejectedException("delta must not be 0");
        }
        if (product.stock + delta < 0) {
            throw new CommandRejectedException("only " + product.stock + " of " + sku + " in stock");
        }
        product.stock += delta;
        events.add(new StockAdjusted(nextPosition(), sku, delta, product.stock));
    }

    /**
     * Events recorded after a position, oldest first.
     *
     * @param position last position the caller has seen (0 for everything)
     * @return a copy of the later events
     */
    public List<CatalogEvent> eventsAfter(long position) {
        // Positions are 1-based and gap-free, so position n sits at index n - 1.
        int from = (int) Math.min(Math.max(position, 0), events.size());
        return List.copyOf(events.subList(from, events.size()));
    }

    /**
     * Position of the newest event.
     *
     * @return the position, 0 if there is none
     */
    public long lastPosition() {
        return events.size();
    }

    private long nextPosition() {
        return events.size() + 1L;
    }

    private Product product(String sku) {
        Product product = products.get(sku);
        if (product == null) {
            throw new CommandRejectedException("unknown product " + sku);
        }
        return product;
    }

    private static void requirePositivePrice(long priceCents) {
        if (priceCents <= 0) {
            throw new CommandRejectedException("price must be positive");
        }
    }
}
