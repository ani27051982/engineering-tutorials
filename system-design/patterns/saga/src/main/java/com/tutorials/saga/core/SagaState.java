package com.tutorials.saga.core;

/**
 * Where a saga is. Each active state has exactly one step in flight; the rank orders states
 * so that a late or duplicated message about an earlier state is recognised and ignored.
 *
 * <pre>
 *   NEW -> RESERVING -> CHARGING -> SHIPPING -> COMMITTING -> COMPLETED
 *              |            |  (pivot)
 *              |            +-> COMPENSATING (release stock) -> COMPENSATED
 *              +-> COMPENSATED (out of stock: only the order is rejected)
 *              +-> COMPENSATING (no answer after the last attempt)
 * </pre>
 *
 * {@code FAILED} is reached only when a step after the pivot is refused, which a correct
 * system never does; the consistency check counts it as inconsistent.
 *
 * @author Animesh Kumar Dubey
 */
public enum SagaState {
    /** Created (order PENDING), no command sent yet. */
    NEW(0, null),
    /** Reserving stock. */
    RESERVING(1, Step.RESERVE),
    /** Charging the card (the pivot). */
    CHARGING(2, Step.CHARGE),
    /** Booking the shipment. */
    SHIPPING(3, Step.SHIP),
    /** Releasing stock after a failure before the pivot. */
    COMPENSATING(3, Step.RELEASE),
    /** Committing the reservation. */
    COMMITTING(4, Step.COMMIT),
    /** Done: order approved. */
    COMPLETED(5, null),
    /** Rolled back: order rejected, nothing charged, stock given back. */
    COMPENSATED(5, null),
    /** A step after the pivot was refused: needs a person. */
    FAILED(5, null);

    private final int rank;
    private final Step step;

    SagaState(int rank, Step step) {
        this.rank = rank;
        this.step = step;
    }

    /** @return progress rank (terminal states are 5) */
    public int rank() {
        return rank;
    }

    /** @return the step in flight in this state, or null */
    public Step step() {
        return step;
    }

    /** @return true for COMPLETED, COMPENSATED and FAILED */
    public boolean terminal() {
        return rank == 5;
    }
}
