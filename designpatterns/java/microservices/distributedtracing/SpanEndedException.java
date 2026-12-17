package microservices.distributedtracing;

/**
 * Thrown when a finished span is changed or ended a second time.
 *
 * @author Animesh Kumar Dubey
 */
public final class SpanEndedException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param spanName the span that was already ended
     */
    public SpanEndedException(String spanName) {
        super("span already ended: " + spanName);
    }
}
