package microservices.featureflags;

/**
 * An invalid definition or an operation on a flag that does not exist.
 *
 * @author Animesh Kumar Dubey
 */
public final class FlagException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what was wrong
     */
    public FlagException(String message) {
        super(message);
    }
}
