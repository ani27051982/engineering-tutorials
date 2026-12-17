package behavioral.interpreter;

/**
 * The context has no value for a variable used by the expression.
 *
 * @author Animesh Kumar Dubey
 */
public final class UnknownVariableException extends ExpressionException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public UnknownVariableException(String message) {
        super(message);
    }
}
