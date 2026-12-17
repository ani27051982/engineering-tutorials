package behavioral.state;

/**
 * PAID: may be shipped or cancelled (a refund would happen elsewhere).
 *
 * @author Animesh Kumar Dubey
 */
public final class PaidState implements OrderState {

    /** The shared instance. */
    public static final PaidState INSTANCE = new PaidState();

    private PaidState() {
    }

    @Override
    public OrderStatus status() {
        return OrderStatus.PAID;
    }

    @Override
    public OrderState ship() {
        return ShippedState.INSTANCE;
    }

    @Override
    public OrderState cancel() {
        return CancelledState.INSTANCE;
    }
}
