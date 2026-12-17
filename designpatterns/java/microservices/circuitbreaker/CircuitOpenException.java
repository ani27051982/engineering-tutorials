package microservices.circuitbreaker;

/**
 * Thrown instead of calling the protected action while the breaker is OPEN.
 *
 * @author Animesh Kumar Dubey
 */
public final class CircuitOpenException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param retryInMillis milliseconds until the breaker will allow a trial call
     */
    public CircuitOpenException(long retryInMillis) {
        super("circuit open, retry in " + retryInMillis + " ms");
    }
}
