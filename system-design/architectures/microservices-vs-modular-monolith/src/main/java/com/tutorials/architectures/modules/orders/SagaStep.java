package com.tutorials.architectures.modules.orders;

/**
 * The saga log's state for one order. A step whose name ends in {@code ING} is written
 * BEFORE the remote call it names, so recovery after a crash knows the call may have
 * happened.
 *
 * @author Animesh Kumar Dubey
 */
public enum SagaStep {
    /** Order written as PENDING. */
    STARTED,
    /** About to ask inventory to reserve. */
    RESERVING,
    /** Stock held. */
    RESERVED,
    /** About to ask payments to charge. */
    CHARGING,
    /** Money taken. */
    CHARGED,
    /** Selling the stock, confirming the order, clearing the cart. */
    COMPLETING,
    /** Finished forward. */
    DONE,
    /** Undoing the steps done so far. */
    COMPENSATING,
    /** Finished backward. */
    COMPENSATED;

    /** @return true when the saga needs no more work */
    public boolean terminal() {
        return this == DONE || this == COMPENSATED;
    }
}
