package com.tutorials.architectures.modules.catalog.internal;

import com.tutorials.architectures.db.Schema;
import com.tutorials.architectures.modules.catalog.CatalogApi;
import com.tutorials.architectures.modules.catalog.Product;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Catalog implementation: one table {@code catalog.products} keyed by SKU.
 *
 * @author Animesh Kumar Dubey
 */
public final class CatalogModule implements CatalogApi {

    private static final String PRODUCTS = "products";

    private final Schema schema;

    /**
     * Creates the module.
     *
     * @param schema its schema
     */
    public CatalogModule(Schema schema) {
        this.schema = schema;
    }

    @Override
    public List<Product> products(int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit must be >= 1");
        }
        List<Product> all = schema.scan(PRODUCTS, Product.class);
        return all.subList(0, Math.min(limit, all.size()));
    }

    @Override
    public Optional<Product> product(String sku) {
        return Optional.ofNullable(schema.get(PRODUCTS, sku, Product.class));
    }

    @Override
    public Map<String, Long> prices(Collection<String> skus) {
        return schema.inTransaction(() -> {
            Map<String, Long> out = new LinkedHashMap<>();
            for (String sku : skus) {
                Product p = schema.get(PRODUCTS, sku, Product.class);
                if (p != null) {
                    out.put(sku, p.priceCents());
                }
            }
            return out;
        });
    }

    @Override
    public void upsert(Product product) {
        schema.put(PRODUCTS, product.sku(), product);
    }
}
