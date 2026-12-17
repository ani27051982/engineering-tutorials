package microservices.pubsub;

/** No subscription has this name. */
public final class UnknownSubscriptionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public UnknownSubscriptionException(String message) {
        super(message);
    }
}
