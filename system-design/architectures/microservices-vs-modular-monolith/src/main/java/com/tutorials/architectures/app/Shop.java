package com.tutorials.architectures.app;

import com.tutorials.architectures.modules.cart.Cart;
import com.tutorials.architectures.modules.catalog.Product;
import com.tutorials.architectures.modules.orders.CheckoutResult;
import com.tutorials.architectures.modules.orders.Order;
import com.tutorials.architectures.psp.FakePaymentProvider;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The public API of the shop, implemented twice: by the modular monolith (one process, one
 * database) and by the microservices (a gateway in front of five services with five
 * databases). The HTTP layer ({@code http.ShopHttpServer}) serves either through the same
 * routes.
 *
 * @author Animesh Kumar Dubey
 */
public interface Shop extends AutoCloseable {

    /** @return {@code monolith} or {@code microservices} */
    String mode();

    /**
     * Lists products.
     *
     * @param limit at most this many
     * @return the products
     */
    List<Product> products(int limit);

    /**
     * One product.
     *
     * @param sku the SKU
     * @return the product, or empty
     */
    Optional<Product> product(String sku);

    /**
     * Adds to a cart.
     *
     * @param userId the user
     * @param sku    the product
     * @param qty    units
     * @return the cart
     */
    Cart addToCart(String userId, String sku, int qty);

    /**
     * A cart.
     *
     * @param userId the user
     * @return the cart
     */
    Cart cart(String userId);

    /**
     * Buys the cart.
     *
     * @param userId     the user
     * @param checkoutId idempotency key or null
     * @return the result
     */
    CheckoutResult checkout(String userId, String checkoutId);

    /**
     * One order.
     *
     * @param orderId the id
     * @return the order, or empty
     */
    Optional<Order> order(String orderId);

    /**
     * Units that can still be bought.
     *
     * @param sku the product
     * @return available units
     */
    int available(String sku);

    /** @return processes, databases and their addresses */
    Map<String, Object> topology();

    /** @return counters: database commits, RPCs, sagas, provider calls */
    Map<String, Object> stats();

    /**
     * Stops a component: {@code process} for the monolith (everything goes), a service name for
     * the microservices (that service goes).
     *
     * @param component what to stop
     */
    void stop(String component);

    /**
     * Starts a stopped component again.
     *
     * @param component what to start
     */
    void start(String component);

    /** @return the external payment provider of this deployment (for fault injection) */
    FakePaymentProvider psp();

    @Override
    void close();
}
