package behavioral.state;

/**
 * DELIVERED: terminal, every event is rejected (all defaults).
 *
 * @author Animesh Kumar Dubey
 */
public final class DeliveredState implements OrderState {

    /** The shared instance. */
    public static final DeliveredState INSTANCE = new DeliveredState();

    private DeliveredState() {
    }

    @Override
    public OrderStatus status() {
        return OrderStatus.DELIVERED;
    }
}
