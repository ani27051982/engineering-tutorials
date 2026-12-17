package behavioral.interpreter;

/**
 * The three kinds of token.
 *
 * @author Animesh Kumar Dubey
 */
public enum TokenKind {
    /** One or more ASCII digits. */
    NUMBER,
    /** {@code [A-Za-z_][A-Za-z0-9_]*}. */
    IDENTIFIER,
    /** One of {@code + - * / ( )}. */
    OPERATOR
}
