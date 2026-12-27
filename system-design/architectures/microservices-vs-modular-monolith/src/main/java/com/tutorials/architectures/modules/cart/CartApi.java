package com.tutorials.architectures.modules.cart;

import java.util.List;

/**
 * The cart module's public API.
 *
 * @author Animesh Kumar Dubey
 */
public interface CartApi {

    /**
     * Adds units of a product (checked against the catalog).
     *
     * @param userId the user
     * @param sku    the product
     * @param qty    units to add
     * @return the cart after the change
     * @throws java.util.NoSuchElementException if the catalog does not know the SKU
     */
    Cart add(String userId, String sku, int qty);

    /**
     * The user's cart (empty if none).
     *
     * @param userId the user
     * @return the cart
     */
    Cart cart(String userId);

    /**
     * Clears the bought lines out of the cart, all or nothing. Units and products the user added
     * after the checkout read the cart stay in it. Idempotent by order id: a repeated call does
     * not take the units a second time.
     *
     * @param orderId the order that bought them (idempotency key)
     * @param userId  the user
     * @param lines   what was bought
     * @return false (and nothing changed) if the cart no longer holds these units, because
     *         another checkout bought them first
     */
    boolean clear(String orderId, String userId, List<CartLine> lines);
}
