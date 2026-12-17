package behavioral.state;

import java.util.function.UnaryOperator;

/**
 * The context of the State pattern: an order that delegates every event to its current state
 * object and then switches to whatever state that object returns.
 *
 * <p>Invariant: the current state only changes when the state object returned normally. An
 * invalid event throws before the assignment, so the order stays in its old state.
 *
 * @author Animesh Kumar Dubey
 */
public final class Order {

    private final String id;
    private OrderState state = NewState.INSTANCE;

    /**
     * Creates an order in state NEW.
     *
     * @param id order id
     */
    public Order(String id) {
        this.id = id;
    }

    /**
     * The order id.
     *
     * @return the id
     */
    public String id() {
        return id;
    }

    /**
     * The current status.
     *
     * @return the status
     */
    public OrderStatus status() {
        return state.status();
    }

    /**
     * Pays the order.
     *
     * @return the new status
     * @throws InvalidTransitionException if not allowed now
     */
    public OrderStatus pay() {
        return apply(OrderState::pay);
    }

    /**
     * Ships the order.
     *
     * @return the new status
     * @throws InvalidTransitionException if not allowed now
     */
    public OrderStatus ship() {
        return apply(OrderState::ship);
    }

    /**
     * Marks the order delivered.
     *
     * @return the new status
     * @throws InvalidTransitionException if not allowed now
     */
    public OrderStatus deliver() {
        return apply(OrderState::deliver);
    }

    /**
     * Cancels the order.
     *
     * @return the new status
     * @throws InvalidTransitionException if not allowed now
     */
    public OrderStatus cancel() {
        return apply(OrderState::cancel);
    }

    /**
     * Dispatches an event by name ({@code pay}, {@code ship}, {@code deliver}, {@code cancel}).
     * This only maps strings to methods; the decision whether the event is allowed stays in the
     * state classes.
     *
     * @param event event name
     * @return the new status
     * @throws InvalidTransitionException if the event is not allowed now
     * @throws IllegalArgumentException if the event name is unknown
     */
    public OrderStatus handle(String event) {
        return switch (event) {
            case "pay" -> pay();
            case "ship" -> ship();
            case "deliver" -> deliver();
            case "cancel" -> cancel();
            default -> throw new IllegalArgumentException("unknown event: " + event);
        };
    }

    /**
     * Restores a status previously read with {@link #status()} (a memento). Meant for undo
     * support such as a command history, not for skipping the lifecycle rules in normal code.
     *
     * @param snapshot status to go back to
     */
    public void restore(OrderStatus snapshot) {
        this.state = OrderState.of(snapshot);
    }

    private OrderStatus apply(UnaryOperator<OrderState> event) {
        OrderState next = event.apply(state); // throws for an invalid event: state untouched
        state = next;
        return next.status();
    }
}
