package com.tutorials.architectures.modules.cart;

/**
 * One line of a cart: a product and a quantity.
 *
 * @param sku the SKU
 * @param qty units, at least 1
 * @author Animesh Kumar Dubey
 */
public record CartLine(String sku, int qty) {

    /** Validates. */
    public CartLine {
        if (qty < 1 || qty > 100) {
            throw new IllegalArgumentException("qty must be 1 to 100");
        }
    }
}
