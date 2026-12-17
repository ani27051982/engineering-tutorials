package behavioral.state;

/**
 * Thrown when an event is not allowed in the order's current state. The order
 * is unchanged.
 *
 * @author Animesh Kumar Dubey
 */
public final class InvalidTransitionException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param from current state
     * @param event the rejected event
     */
    public InvalidTransitionException(OrderStatus from, String event) {
        super("cannot " + event + " an order in state " + from);
    }
}
