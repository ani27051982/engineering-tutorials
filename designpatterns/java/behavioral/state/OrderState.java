package behavioral.state;

/**
 * One state of the order lifecycle. Each event method returns the <em>next</em> state; the
 * defaults reject the event, so a state class only overrides the transitions it allows. Adding a
 * state means adding a class, not editing a growing {@code switch} in every method.
 *
 * <p>States hold no data, so one shared instance of each is enough (see {@link #of}).
 *
 * @author Animesh Kumar Dubey
 */
public sealed interface OrderState
        permits NewState, PaidState, ShippedState, DeliveredState, CancelledState {

    /**
     * The status this state represents.
     *
     * @return the status
     */
    OrderStatus status();

    /**
     * Handles a payment.
     *
     * @return next state
     * @throws InvalidTransitionException unless overridden
     */
    default OrderState pay() {
        throw new InvalidTransitionException(status(), "pay");
    }

    /**
     * Handles shipping.
     *
     * @return next state
     * @throws InvalidTransitionException unless overridden
     */
    default OrderState ship() {
        throw new InvalidTransitionException(status(), "ship");
    }

    /**
     * Handles delivery.
     *
     * @return next state
     * @throws InvalidTransitionException unless overridden
     */
    default OrderState deliver() {
        throw new InvalidTransitionException(status(), "deliver");
    }

    /**
     * Handles cancellation.
     *
     * @return next state
     * @throws InvalidTransitionException unless overridden
     */
    default OrderState cancel() {
        throw new InvalidTransitionException(status(), "cancel");
    }

    /**
     * The shared state object for a status (used to start in a state or to restore a snapshot).
     *
     * @param status the status
     * @return its state object
     */
    static OrderState of(OrderStatus status) {
        return switch (status) {
            case NEW -> NewState.INSTANCE;
            case PAID -> PaidState.INSTANCE;
            case SHIPPED -> ShippedState.INSTANCE;
            case DELIVERED -> DeliveredState.INSTANCE;
            case CANCELLED -> CancelledState.INSTANCE;
        };
    }
}
