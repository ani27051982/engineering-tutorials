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

    /**
     * Runnable demo of the State lesson: an order moves NEW -> PAID -> SHIPPED -> DELIVERED, each
     * state object deciding which events it accepts; a forbidden event throws and leaves the order
     * where it was; events can also be dispatched by name.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=behavioral.state.Order}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== State: Order ==");
        Order order = new Order("o1");
        System.out.println("new Order(o1) -> " + order.status());
        System.out.println("pay() -> " + order.pay());
        System.out.println("ship() -> " + order.ship());
        try {
            order.cancel();
        } catch (InvalidTransitionException e) {
            // The ShippedState simply has no cancel transition; no if/else on a status field needed.
            System.out.println("cancel() -> error: " + e.getMessage() + "; still " + order.status());
        }
        System.out.println("handle(\"deliver\") -> " + order.handle("deliver"));
        Order second = new Order("o2");
        System.out.println("new Order(o2).cancel() -> " + second.cancel());
        try {
            second.pay();
        } catch (InvalidTransitionException e) {
            System.out.println("pay() on a cancelled order -> error: " + e.getMessage());
        }
        try {
            second.handle("refund");
        } catch (IllegalArgumentException e) {
            System.out.println("handle(\"refund\") -> error: " + e.getMessage());
        }
    }
}
