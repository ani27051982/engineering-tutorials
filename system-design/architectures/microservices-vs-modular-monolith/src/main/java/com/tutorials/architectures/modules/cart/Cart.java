package com.tutorials.architectures.modules.cart;

import java.util.List;

/**
 * A user's cart.
 *
 * @param userId the user
 * @param lines  lines in the order they were added (one per SKU)
 * @author Animesh Kumar Dubey
 */
public record Cart(String userId, List<CartLine> lines) {

    /** Copies the lines. */
    public Cart {
        lines = List.copyOf(lines);
    }

    /** @return true when there is nothing to buy */
    public boolean isEmpty() {
        return lines.isEmpty();
    }
}
