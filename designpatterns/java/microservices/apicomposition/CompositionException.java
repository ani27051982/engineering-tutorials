package microservices.apicomposition;

/**
 * A required part failed, so the whole composition failed.
 *
 * @author Animesh Kumar Dubey
 */
public final class CompositionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Name of the first failed required part, in part order. */
    private final String part;

    /**
     * Creates the exception.
     *
     * @param part the first failed required part
     * @param cause the downstream error
     */
    public CompositionException(String part, Throwable cause) {
        super("required part '" + part + "' failed: " + cause.getMessage(), cause);
        this.part = part;
    }

    /**
     * The failed required part.
     *
     * @return its name
     */
    public String part() {
        return part;
    }
}
