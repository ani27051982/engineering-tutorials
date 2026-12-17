package microservices.stranglerfig;

/**
 * An invalid prefix or a migration step that does not fit the current state.
 *
 * @author Animesh Kumar Dubey
 */
public final class StranglerException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what was wrong
     */
    public StranglerException(String message) {
        super(message);
    }
}
