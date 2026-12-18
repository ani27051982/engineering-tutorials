package com.tutorials.architectures.modules.catalog;

/**
 * A product as the catalog module publishes it.
 *
 * @param sku        stock keeping unit, for example {@code sku-001}
 * @param name       display name
 * @param priceCents price in minor units
 * @author Animesh Kumar Dubey
 */
public record Product(String sku, String name, long priceCents) {

    /** Validates. */
    public Product {
        if (sku == null || !sku.matches("[a-z0-9-]{1,32}")) {
            throw new IllegalArgumentException("bad sku " + sku);
        }
        if (priceCents <= 0) {
            throw new IllegalArgumentException("price must be positive");
        }
    }
}
