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

    /** Most tokens one expression may have; every operator adds a level to the tree. */
    public static final int MAX_TOKENS = 1000;

    /** Deepest nesting of parentheses and unary minus, counted together. */
    public static final int MAX_NESTING = 100;

    private final List<Token> tokens;
    private int pos;
    private int nesting;

    private Parser(List<Token> tokens) {
        this.tokens = tokens;
    }

    /**
     * Parses the whole of {@code source} into an expression tree.
     *
     * @param source expression text
     * @return the tree
     * @throws ExpressionSyntaxException for empty input, a stray or missing token, or tokens left over
     *     after a complete expression, more than {@link #MAX_TOKENS} tokens or nesting deeper than
     *     {@link #MAX_NESTING}
     */
    public static Expression parse(String source) {
        Parser parser = new Parser(Tokenizer.tokenize(source));
        // Parser and tree are recursive: without limits a long or deeply nested input ends in a
        // StackOverflowError instead of a syntax error.
        if (parser.tokens.size() > MAX_TOKENS) {
            throw new ExpressionSyntaxException("more than " + MAX_TOKENS + " tokens");
        }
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
            enter();
            Expression operand = unary();
            nesting--;
            return new Negate(operand);
        }
        return primary();
    }

    private void enter() {
        if (++nesting > MAX_NESTING) {
            throw new ExpressionSyntaxException("nested deeper than " + MAX_NESTING + " levels");
        }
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
                    enter();
                    Expression inner = expression();
                    if (!atOperator(")")) {
                        throw new ExpressionSyntaxException("expected ')'");
                    }
                    pos++;
                    nesting--;
                    return inner;
                }
                throw new ExpressionSyntaxException("unexpected '" + token.text() + "'");
        }
    }
}
