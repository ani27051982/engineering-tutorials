package com.tutorials.architectures.modules.orders;

import com.tutorials.architectures.modules.payments.PaymentResult;

/**
 * The orders module of the modular monolith. {@link #checkout} runs the three steps below in
 * a row; they are public so the load simulation can let simulated time pass between them.
 *
 * <ol>
 *   <li>{@link #prepare}: read the cart and the prices (no transaction needed);</li>
 *   <li>{@link #pay}: call the payment provider through the payments module, OUTSIDE any
 *       database transaction;</li>
 *   <li>{@link #commit}: ONE local ACID transaction that reserves and sells the stock,
 *       writes the order and clears the bought lines out of the cart, across the schemas of three
 *       modules. If the stock is short or the cart has changed, the whole transaction rolls back
 *       and the payment is refunded (the only compensation the monolith needs, because the
 *       provider is outside its database).</li>
 * </ol>
 * The provider is outside the transaction, so a refund that fails, or a crash between {@link #pay}
 * and {@link #commit}, leaves a payment without an order. {@link #reconcile} finds and refunds it.
 *
 * @author Animesh Kumar Dubey
 */
public interface TransactionalOrders extends OrdersApi {

    /**
     * Reads the cart and prices.
     *
     * @param userId     the customer
     * @param checkoutId idempotency key or null
     * @return the prepared checkout (an empty cart has no lines)
     */
    Prepared prepare(String userId, String checkoutId);

    /**
     * Charges the customer.
     *
     * @param p the prepared checkout
     * @return the payment result
     * @throws com.tutorials.architectures.shared.DependencyException if the provider failed
     */
    PaymentResult pay(Prepared p);

    /**
     * Finishes the checkout after the payment step: the local transaction if the payment was
     * approved, a rejected order if it was declined.
     *
     * @param p       the prepared checkout
     * @param payment the payment result
     * @return the result
     */
    CheckoutResult commit(Prepared p, PaymentResult payment);

    /**
     * Finishes a checkout whose payment call failed: stores the order as cancelled and voids the
     * payment. No stock or cart row changes.
     *
     * @param p     the prepared checkout
     * @param error the failure
     * @return a {@code FAILED} result (or the confirmed order, if a parallel repeat of this
     *         checkout finished it with the same payment)
     */
    CheckoutResult paymentFailed(Prepared p, RuntimeException error);

    /**
     * The background job that gives stranded money back: compares the payments with the orders
     * and refunds or voids every payment that had no confirmed order in this pass and in the pass
     * before. Call it at an interval longer than a checkout can take (a payment seen only once
     * probably belongs to a checkout that is still running). If a slow checkout is overtaken all
     * the same, it finds its order cancelled and sells nothing.
     *
     * @return how many payments were settled
     */
    int reconcile();
}
