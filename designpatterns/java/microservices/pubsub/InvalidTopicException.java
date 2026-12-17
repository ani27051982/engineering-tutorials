package microservices.pubsub;

/** A topic or pattern has an empty segment, or a misplaced {@code *}. */
public final class InvalidTopicException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public InvalidTopicException(String message) {
        super(message);
    }
}
