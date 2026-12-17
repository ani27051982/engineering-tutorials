package behavioral.interpreter;

/**
 * The text is not a valid expression (bad character, missing operand or
 * parenthesis, leftover tokens).
 *
 * @author Animesh Kumar Dubey
 */
public final class ExpressionSyntaxException extends ExpressionException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public ExpressionSyntaxException(String message) {
        super(message);
    }
}
