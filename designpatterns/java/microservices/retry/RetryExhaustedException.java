package microservices.retry;

/**
 * Thrown when every attempt failed; the last failure is the cause.
 *
 * @author Animesh Kumar Dubey
 */
public final class RetryExhaustedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Attempts made before giving up. */
    private final int attempts;

    /**
     * Creates the exception.
     *
     * @param attempts attempts made
     * @param lastFailure exception of the final attempt
     */
    public RetryExhaustedException(int attempts, RuntimeException lastFailure) {
        super("gave up after " + attempts + " attempt(s): " + lastFailure.getMessage(), lastFailure);
        this.attempts = attempts;
    }

    /**
     * Attempts made before giving up.
     *
     * @return attempt count
     */
    public int attempts() {
        return attempts;
    }
}
