package behavioral.state;

/**
 * The names of the order lifecycle states, as used in the shared {@code
 * state.json} fixture.
 *
 * @author Animesh Kumar Dubey
 */
public enum OrderStatus {
    /** Created, not paid. */
    NEW,
    /** Paid, waiting to ship. */
    PAID,
    /** Handed to the carrier. */
    SHIPPED,
    /** Received by the customer (terminal). */
    DELIVERED,
    /** Cancelled before shipping (terminal). */
    CANCELLED
}
