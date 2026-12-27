package com.tutorials.architectures.modules.orders;

import java.util.List;
import java.util.Optional;

/**
 * The orders module's public API. Both implementations (one local transaction in the
 * modular monolith, a saga in the microservices) answer the same calls.
 *
 * @author Animesh Kumar Dubey
 */
public interface OrdersApi {

    /**
     * Buys the user's cart.
     *
     * @param userId     the customer
     * @param checkoutId client-chosen idempotency key (the order id becomes {@code ord-<checkoutId>});
     *                   null to let the module number the order ({@code ordn-000001}, ...: another
     *                   prefix, so a client can never pick a number the module will hand out)
     * @return the result
     * @throws IllegalStateException if this checkout id already belongs to another customer's order
     */
    CheckoutResult checkout(String userId, String checkoutId);

    /**
     * One order.
     *
     * @param orderId the id
     * @return the order, or empty
     */
    Optional<Order> order(String orderId);

    /** @return every order in id order */
    List<Order> orders();

    /** @return {@code transactional} or {@code saga} */
    String style();
}
