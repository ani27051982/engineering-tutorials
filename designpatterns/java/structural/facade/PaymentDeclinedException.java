package structural.facade;

/**
 * Thrown by {@link PaymentService#charge} when a charge is refused.
 *
 * @author Animesh Kumar Dubey
 */
public final class PaymentDeclinedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message why the payment was declined
     */
    public PaymentDeclinedException(String message) {
        super(message);
    }
}
