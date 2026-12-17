package behavioral.interpreter;

/**
 * Base class of every interpreter error, so callers can catch them all at once.
 *
 * @author Animesh Kumar Dubey
 */
public class ExpressionException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public ExpressionException(String message) {
        super(message);
    }
}
