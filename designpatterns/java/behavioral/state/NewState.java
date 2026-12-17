package behavioral.state;

/**
 * NEW: may be paid or cancelled.
 *
 * @author Animesh Kumar Dubey
 */
public final class NewState implements OrderState {

    /** The shared instance. */
    public static final NewState INSTANCE = new NewState();

    private NewState() {
    }

    @Override
    public OrderStatus status() {
        return OrderStatus.NEW;
    }

    @Override
    public OrderState pay() {
        return PaidState.INSTANCE;
    }

    @Override
    public OrderState cancel() {
        return CancelledState.INSTANCE;
    }
}
