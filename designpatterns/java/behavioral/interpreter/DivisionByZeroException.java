package behavioral.interpreter;

/**
 * The right operand of a division evaluated to 0.
 *
 * @author Animesh Kumar Dubey
 */
public final class DivisionByZeroException extends ExpressionException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public DivisionByZeroException(String message) {
        super(message);
    }
}
