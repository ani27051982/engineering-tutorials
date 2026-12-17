package behavioral.state;

/**
 * CANCELLED: terminal, every event is rejected (all defaults).
 *
 * @author Animesh Kumar Dubey
 */
public final class CancelledState implements OrderState {

    /** The shared instance. */
    public static final CancelledState INSTANCE = new CancelledState();

    private CancelledState() {
    }

    @Override
    public OrderStatus status() {
        return OrderStatus.CANCELLED;
    }
}
