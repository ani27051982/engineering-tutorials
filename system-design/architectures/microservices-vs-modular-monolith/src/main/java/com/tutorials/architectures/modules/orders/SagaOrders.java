package com.tutorials.architectures.modules.orders;

/**
 * The orders module of the microservices: checkout as an orchestrated saga. Each step makes
 * one remote call and records its progress in the saga log (in the orders database) before
 * the call; a failure runs the compensations of the steps already done, in reverse order.
 *
 * <ol>
 *   <li>{@link #start}: read the cart and prices, write the order as {@code PENDING};</li>
 *   <li>{@link #reserve}: inventory holds the stock (idempotency key = order id);</li>
 *   <li>{@link #charge}: payments charges the card (same key);</li>
 *   <li>{@link #complete}: inventory sells the held stock, the bought lines leave the cart, the
 *       order becomes {@code CONFIRMED}.</li>
 * </ol>
 * Compensations ({@link #compensate}): refund or void the payment, release the stock, mark
 * the order {@code CANCELLED} (or {@code REJECTED} when nothing had been taken).
 *
 * @author Animesh Kumar Dubey
 */
public interface SagaOrders extends OrdersApi {

    /**
     * The sagas that are not finished: running, or waiting for recovery.
     *
     * @param sagas           how many
     * @param oldestAgeMicros time since the oldest of them started (0 if there is none)
     */
    record Backlog(int sagas, long oldestAgeMicros) {
    }

    /**
     * Step 1.
     *
     * @param userId     the customer
     * @param checkoutId idempotency key or null
     * @return the run (failed with {@code EMPTY_CART} when there is nothing to buy, or with
     *         {@code CART_CHANGED} when another saga is buying this cart or has just bought it)
     */
    SagaRun start(String userId, String checkoutId);

    /**
     * Step 2.
     *
     * @param run the run
     * @return the run, failed with {@code OUT_OF_STOCK} or {@code FAILED} if the step failed
     */
    SagaRun reserve(SagaRun run);

    /**
     * Step 3.
     *
     * @param run the run
     * @return the run, failed with {@code PAYMENT_DECLINED} or {@code FAILED} if the step failed
     */
    SagaRun charge(SagaRun run);

    /**
     * Step 4.
     *
     * @param run a run that was charged
     * @return {@code CONFIRMED}, or {@code PENDING} if a dependency failed (recovery finishes it)
     */
    CheckoutResult complete(SagaRun run);

    /**
     * Undoes what a failed run did.
     *
     * @param run a failed run
     * @return the run's failure outcome, with the compensations it ran
     */
    CheckoutResult compensate(SagaRun run);

    /**
     * After a restart: finishes every saga the log shows as unfinished, forward if the money
     * was taken, backward otherwise. A saga that cannot be finished does not stop the others; its
     * exception is thrown once all of them were tried.
     *
     * @return how many sagas were finished
     */
    int recover();

    /**
     * The background version of {@link #recover}: only sagas whose log was not updated for
     * {@code ageMicros} (older ones are stuck; younger ones are probably still running).
     *
     * @param ageMicros minimum age of the last log update
     * @return how many sagas were finished
     */
    int recoverOlderThan(long ageMicros);

    /** @return the unfinished sagas, for metrics and alerts */
    Backlog backlog();
}
