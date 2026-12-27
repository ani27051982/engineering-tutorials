package behavioral.interpreter;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns source text into tokens; whitespace (space, tab, CR, LF) is skipped.
 *
 * @author Animesh Kumar Dubey
 */
public final class Tokenizer {

    /** Largest number literal, 2^53 - 1, so JavaScript and R can hold every literal exactly. */
    public static final long MAX_LITERAL = 9_007_199_254_740_991L;

    private Tokenizer() {
    }

    // Explicit ASCII ranges: Character.isLetter would also accept letters such as 'é'.
    private static boolean isDigit(char ch) {
        return ch >= '0' && ch <= '9';
    }

    private static boolean isIdentifierStart(char ch) {
        return ch == '_' || (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z');
    }

    /**
     * Splits {@code source} into tokens.
     *
     * @param source expression text
     * @return the tokens in order
     * @throws ExpressionSyntaxException for any other character or a literal above {@link #MAX_LITERAL}
     */
    public static List<Token> tokenize(String source) {
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        while (i < source.length()) {
            char ch = source.charAt(i);
            if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') {
                i++;
            } else if (isDigit(ch)) {
                int j = i;
                while (j < source.length() && isDigit(source.charAt(j))) {
                    j++;
                }
                String digits = source.substring(i, j);
                // Leading zeros do not count. More than 16 digits after them cannot be <= 2^53 - 1,
                // and parseLong would overflow past 19.
                String significant = digits.replaceFirst("^0+(?=.)", "");
                if (significant.length() > 16 || Long.parseLong(significant) > MAX_LITERAL) {
                    throw new ExpressionSyntaxException("number " + digits + " is too large");
                }
                tokens.add(new Token(TokenKind.NUMBER, digits));
                i = j;
            } else if (isIdentifierStart(ch)) {
                int j = i;
                while (j < source.length() && (isIdentifierStart(source.charAt(j)) || isDigit(source.charAt(j)))) {
                    j++;
                }
                tokens.add(new Token(TokenKind.IDENTIFIER, source.substring(i, j)));
                i = j;
            } else if ("+-*/()".indexOf(ch) >= 0) {
                tokens.add(new Token(TokenKind.OPERATOR, String.valueOf(ch)));
                i++;
            } else {
                throw new ExpressionSyntaxException("unexpected character '" + ch + "' at position " + i);
            }
        }
        return tokens;
    }
}
