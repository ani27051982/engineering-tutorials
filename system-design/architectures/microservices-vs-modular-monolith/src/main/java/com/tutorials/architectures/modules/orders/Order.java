package com.tutorials.architectures.modules.orders;

import com.tutorials.architectures.modules.cart.CartLine;
import java.util.List;

/**
 * An order (table {@code orders.orders}).
 *
 * @param id          order id
 * @param userId      the customer
 * @param lines       what was bought
 * @param amountCents total
 * @param status      state
 * @param reason      why it was rejected or cancelled, or null
 * @author Animesh Kumar Dubey
 */
public record Order(String id, String userId, List<CartLine> lines, long amountCents, OrderStatus status,
                    String reason) {

    /** Copies the lines. */
    public Order {
        lines = List.copyOf(lines);
    }

    /**
     * Copy with another status.
     *
     * @param s      the status
     * @param reason the reason, or null
     * @return the copy
     */
    public Order with(OrderStatus s, String reason) {
        return new Order(id, userId, lines, amountCents, s, reason);
    }
}
