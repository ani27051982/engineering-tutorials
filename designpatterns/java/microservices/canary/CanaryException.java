package microservices.canary;

/**
 * Invalid settings, an unknown version, or a step the current state forbids.
 *
 * @author Animesh Kumar Dubey
 */
public final class CanaryException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what was refused
     */
    public CanaryException(String message) {
        super(message);
    }
}
