package microservices.bulkhead;

/**
 * Thrown by {@link Bulkhead#execute(java.util.function.Supplier)} when no slot
 * is free.
 *
 * @author Animesh Kumar Dubey
 */
public final class BulkheadFullException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Name of the bulkhead that was full. */
    private final String bulkhead;

    /**
     * Creates the exception.
     *
     * @param bulkhead name of the full bulkhead
     */
    public BulkheadFullException(String bulkhead) {
        super("bulkhead '" + bulkhead + "' is full");
        this.bulkhead = bulkhead;
    }

    /**
     * Which bulkhead turned the call away.
     *
     * @return the bulkhead's name
     */
    public String bulkhead() {
        return bulkhead;
    }

    /**
     * The HTTP status a gateway should answer with.
     *
     * @return 503 Service Unavailable
     */
    public int httpStatus() {
        return 503;
    }
}
