package com.tutorials.architectures.modules.cart;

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
     * Empties the cart. Idempotent: clearing an empty cart is not an error.
     *
     * @param userId the user
     */
    void clear(String userId);
}
