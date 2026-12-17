package microservices.timeout;

/**
 * The request's budget is spent, so the downstream call was not made at all.
 *
 * @author Animesh Kumar Dubey
 */
public final class DeadlineExceededException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Creates the exception. */
    public DeadlineExceededException() {
        super("request budget spent; call not made");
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
