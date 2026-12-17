package microservices.timeout;

/** A downstream call did not answer within its timeout. */
public final class CallTimeoutException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what timed out
     */
    public CallTimeoutException(String message) {
        super(message);
    }

    /**
     * The HTTP status a gateway should answer with.
     *
     * @return 504 Gateway Timeout
     */
    public int httpStatus() {
        return 504;
    }
}
