package microservices.pubsub;

/**
 * A subscription with this name already exists.
 *
 * @author Animesh Kumar Dubey
 */
public final class DuplicateSubscriptionException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public DuplicateSubscriptionException(String message) {
        super(message);
    }
}
