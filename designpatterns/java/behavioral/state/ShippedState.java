package behavioral.state;

/**
 * SHIPPED: may only be delivered; it is too late to cancel.
 *
 * @author Animesh Kumar Dubey
 */
public final class ShippedState implements OrderState {

    /** The shared instance. */
    public static final ShippedState INSTANCE = new ShippedState();

    private ShippedState() {
    }

    @Override
    public OrderStatus status() {
        return OrderStatus.SHIPPED;
    }

    @Override
    public OrderState deliver() {
        return DeliveredState.INSTANCE;
    }
}
