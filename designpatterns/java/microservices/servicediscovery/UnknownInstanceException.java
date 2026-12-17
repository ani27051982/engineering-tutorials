package microservices.servicediscovery;

/**
 * A heartbeat named an instance that is not (or no longer) registered.
 *
 * @author Animesh Kumar Dubey
 */
public final class UnknownInstanceException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public UnknownInstanceException(String message) {
        super(message);
    }
}
