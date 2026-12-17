package behavioral.interpreter;

import java.util.List;

/**
 * Recursive-descent parser: one method per grammar rule.
 *
 * <pre>
 * expression := term (("+" | "-") term)*      left associative
 * term       := unary (("*" | "/") unary)*    left associative
 * unary      := "-" unary | primary           binds tightest
 * primary    := NUMBER | IDENTIFIER | "(" expression ")"
 * </pre>
 *
 * @author Animesh Kumar Dubey
 */
public final class Parser {

    private final List<Token> tokens;
    private int pos;

    private Parser(List<Token> tokens) {
        this.tokens = tokens;
    }

    /**
     * Parses the whole of {@code source} into an expression tree.
     *
     * @param source expression text
     * @return the tree
     * @throws ExpressionSyntaxException for empty input, a stray or missing token, or tokens left over
     *     after a complete expression
     */
    public static Expression parse(String source) {
        Parser parser = new Parser(Tokenizer.tokenize(source));
        Expression tree = parser.expression();
        if (parser.pos < parser.tokens.size()) {
            throw new ExpressionSyntaxException("unexpected '" + parser.tokens.get(parser.pos).text()
                    + "' after the expression");
        }
        return tree;
    }

    private boolean atOperator(String symbol) {
        if (pos >= tokens.size()) {
            return false;
        }
        Token token = tokens.get(pos);
        return token.kind() == TokenKind.OPERATOR && token.text().equals(symbol);
    }

    private Expression expression() {
        Expression node = term();
        // A loop, not right recursion, is what makes "10 - 3 - 2" mean (10 - 3) - 2.
        while (true) {
            if (atOperator("+")) {
                pos++;
                node = new Add(node, term());
            } else if (atOperator("-")) {
                pos++;
                node = new Subtract(node, term());
            } else {
                return node;
            }
        }
    }

    private Expression term() {
        Expression node = unary();
        while (true) {
            if (atOperator("*")) {
                pos++;
                node = new Multiply(node, unary());
            } else if (atOperator("/")) {
                pos++;
                node = new Divide(node, unary());
            } else {
                return node;
            }
        }
    }

    private Expression unary() {
        if (atOperator("-")) {
            pos++;
            return new Negate(unary());
        }
        return primary();
    }

    private Expression primary() {
        if (pos >= tokens.size()) {
            throw new ExpressionSyntaxException("unexpected end of input");
        }
        Token token = tokens.get(pos++);
        switch (token.kind()) {
            case NUMBER:
                return new Number(Long.parseLong(token.text()));
            case IDENTIFIER:
                return new Variable(token.text());
            default:
                if (token.text().equals("(")) {
                    Expression inner = expression();
                    if (!atOperator(")")) {
                        throw new ExpressionSyntaxException("expected ')'");
                    }
                    pos++;
                    return inner;
                }
                throw new ExpressionSyntaxException("unexpected '" + token.text() + "'");
        }
    }
}
