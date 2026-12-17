package microservices.distributedtracing;

/** The spans do not form one trace: empty, mixed traces, a duplicated span id or a cycle. */
public final class TraceException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what is wrong
     */
    public TraceException(String message) {
        super(message);
    }
}
