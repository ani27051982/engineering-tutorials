package behavioral.interpreter;

/**
 * One token of the source text.
 *
 * @param kind what kind of token
 * @param text the exact characters
 *
 * @author Animesh Kumar Dubey
 */
public record Token(TokenKind kind, String text) {
}
