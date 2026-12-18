package com.tutorials.architectures.modules.orders;

import com.tutorials.architectures.modules.cart.CartLine;
import java.util.List;
import java.util.Map;

/**
 * A checkout of the transactional (monolith) style after its reads: the cart and its prices.
 *
 * @param orderId     the order id
 * @param userId      the customer
 * @param lines       the cart lines
 * @param prices      SKU to unit price
 * @param amountCents total
 * @param steps       steps so far
 * @author Animesh Kumar Dubey
 */
public record Prepared(String orderId, String userId, List<CartLine> lines, Map<String, Long> prices,
                       long amountCents, List<String> steps) {

    /** Copies the collections. */
    public Prepared {
        lines = List.copyOf(lines);
        prices = Map.copyOf(prices);
        steps = List.copyOf(steps);
    }
}
