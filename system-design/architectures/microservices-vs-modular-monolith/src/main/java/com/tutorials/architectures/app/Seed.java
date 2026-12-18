package com.tutorials.architectures.app;

import com.tutorials.architectures.modules.catalog.CatalogApi;
import com.tutorials.architectures.modules.catalog.Product;
import com.tutorials.architectures.modules.inventory.InventoryApi;

/**
 * The same starting data for every deployment: {@code n} products {@code sku-001},
 * {@code sku-002}, ... priced 5.00, 6.00, 7.00, ... with {@code stock} units each.
 *
 * @author Animesh Kumar Dubey
 */
public final class Seed {

    private Seed() {
    }

    /**
     * Seeds the catalog and the stock.
     *
     * @param catalog   catalog API
     * @param inventory inventory API
     * @param n         products
     * @param stock     units per product
     */
    public static void apply(CatalogApi catalog, InventoryApi inventory, int n, int stock) {
        for (int i = 1; i <= n; i++) {
            String sku = sku(i);
            catalog.upsert(new Product(sku, "Product " + i, 400 + 100L * i));
            inventory.setStock(sku, stock);
        }
    }

    /**
     * @param i 1-based product number
     * @return its SKU
     */
    public static String sku(int i) {
        return String.format("sku-%03d", i);
    }
}
