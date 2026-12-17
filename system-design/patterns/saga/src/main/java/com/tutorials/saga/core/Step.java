package com.tutorials.saga.core;

/**
 * The steps of the order saga and their kind in the saga's structure.
 *
 * <pre>
 *   create order (PENDING)   compensatable   compensation: reject order
 *   reserve inventory        compensatable   compensation: release inventory
 *   charge payment           PIVOT           once it succeeds the saga can only go forward
 *   book shipping            retriable       retried until it succeeds, never undone
 *   commit reservation       retriable       turns the pending reservation into a sale
 * </pre>
 *
 * Steps before the pivot may fail and be undone; the pivot is the point of no return;
 * steps after it must be designed so that they cannot fail for business reasons, only
 * transiently, and are retried (that is why shipping is booked after payment, not before:
 * an unbookable address would otherwise need a refund).
 *
 * @author Animesh Kumar Dubey
 */
public enum Step {
    /** Reserve stock: compensatable. */
    RESERVE("reserve", "inventory"),
    /** Charge the card: the pivot transaction. */
    CHARGE("charge", "payment"),
    /** Book the shipment: retriable. */
    SHIP("ship", "shipping"),
    /** Commit the reservation: retriable. */
    COMMIT("commit", "inventory"),
    /** Release the reservation: the compensation of RESERVE, retriable. */
    RELEASE("release", "inventory");

    private final String label;
    private final String participant;

    Step(String label, String participant) {
        this.label = label;
        this.participant = participant;
    }

    /** @return short name used in command ids, for example {@code saga-o-1/reserve} */
    public String label() {
        return label;
    }

    /** @return the bus topic of the participant that runs this step */
    public String participant() {
        return participant;
    }

    /** @return true for the steps that are retried until they succeed */
    public boolean retriable() {
        return this == SHIP || this == COMMIT || this == RELEASE;
    }
}
