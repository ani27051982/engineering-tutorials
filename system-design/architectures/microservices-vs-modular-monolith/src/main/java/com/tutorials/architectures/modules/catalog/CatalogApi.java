package com.tutorials.architectures.modules.catalog;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The catalog module's public API: the only way other modules (and services) reach product
 * data. In the monolith it is a Java call; in the microservices the same interface is
 * implemented by an HTTP client ({@code micro.RemoteCatalog}).
 *
 * @author Animesh Kumar Dubey
 */
public interface CatalogApi {

    /**
     * Lists products in SKU order.
     *
     * @param limit at most this many
     * @return the products
     */
    List<Product> products(int limit);

    /**
     * One product.
     *
     * @param sku the SKU
     * @return the product, or empty if unknown
     */
    Optional<Product> product(String sku);

    /**
     * Current prices of several products (one call, not one per SKU: across a network hop the
     * difference is N round trips).
     *
     * @param skus the SKUs
     * @return SKU to price in cents; unknown SKUs are absent
     */
    Map<String, Long> prices(Collection<String> skus);

    /**
     * Adds or replaces a product (merchandising tools, seeding).
     *
     * @param product the product
     */
    void upsert(Product product);
}
