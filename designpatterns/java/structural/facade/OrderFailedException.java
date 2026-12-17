package structural.facade;

/**
 * Thrown by {@link OrderFacade#placeOrder} when any subsystem fails. By the time it is thrown the
 * facade has already undone the earlier steps, so the caller has nothing to clean up.
 *
 * @author Animesh Kumar Dubey
 */
public final class OrderFailedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     * @param cause the subsystem's exception
     */
    public OrderFailedException(String message, Throwable cause) {
        super(message, cause);
    }
}
