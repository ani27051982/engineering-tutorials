package unit.behavioral.interpreter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import behavioral.interpreter.Add;
import behavioral.interpreter.Divide;
import behavioral.interpreter.DivisionByZeroException;
import behavioral.interpreter.Expression;
import behavioral.interpreter.ExpressionException;
import behavioral.interpreter.ExpressionSyntaxException;
import behavioral.interpreter.Interpreter;
import behavioral.interpreter.Multiply;
import behavioral.interpreter.Negate;
import behavioral.interpreter.Number;
import behavioral.interpreter.Parser;
import behavioral.interpreter.Subtract;
import behavioral.interpreter.Token;
import behavioral.interpreter.TokenKind;
import behavioral.interpreter.Tokenizer;
import behavioral.interpreter.UnknownVariableException;
import behavioral.interpreter.Variable;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Unit tests for Interpreter.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class InterpreterTest {

    @Test
    void tokenizeKindsAndWhitespace() {
        assertEquals(List.of(new Token(TokenKind.NUMBER, "12"), new Token(TokenKind.OPERATOR, "+"),
                new Token(TokenKind.IDENTIFIER, "x_1"), new Token(TokenKind.OPERATOR, "*"),
                new Token(TokenKind.OPERATOR, "("), new Token(TokenKind.IDENTIFIER, "_y"),
                new Token(TokenKind.OPERATOR, ")")), Tokenizer.tokenize(" 12+x_1\t*(\n_y)"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2 $ 3", "1.5", "é", "\u212a", "9007199254740992", "99999999999999999999"})
    void tokenizeRejectsBadCharactersAndHugeLiterals(String source) {
        assertThrows(ExpressionSyntaxException.class, () -> Tokenizer.tokenize(source));
    }

    @Test
    void parseBuildsTheExpectedTree() {
        assertEquals(new Add(new Number(1), new Multiply(new Number(2), new Variable("x"))), Parser.parse("1 + 2 * x"));
        assertEquals(new Negate(new Subtract(new Variable("a"), new Number(1))), Parser.parse("-(a - 1)"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
        "1 + 2 * 3; (1 + (2 * 3)); 7",
        "(1 + 2) * 3; ((1 + 2) * 3); 9",
        "10 - 3 - 2; ((10 - 3) - 2); 5",
        "100 / 10 / 5; ((100 / 10) / 5); 2",
        "-7 / 2; ((-7) / 2); -3",
        "7 / -2; (7 / (-2)); -3",
        "--4; (-(-4)); 4",
        "((7)); 7; 7",
    })
    void precedenceAssociativityAndCanonicalForm(String source, String canonical, long value) {
        Expression tree = Parser.parse(source);
        assertEquals(canonical, tree.toString());
        assertEquals(value, tree.evaluate(Map.of()));
    }

    @Test
    void canonicalStringParsesBackToTheSameTree() {
        Expression tree = Parser.parse("a * -b + c / (d - 1)");
        assertEquals(tree, Parser.parse(tree.toString()));
    }

    @Test
    void oneTreeServesManyContexts() {
        Expression tree = Parser.parse("price * qty");
        assertEquals(5997, tree.evaluate(Map.of("price", 1999L, "qty", 3L)));
        assertEquals(0, tree.evaluate(Map.of("price", 5L, "qty", 0L)));
    }

    @Test
    void unknownVariableIsCaseSensitive() {
        assertThrows(UnknownVariableException.class, () -> Interpreter.evaluate("Price", Map.of("price", 1L)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1 / 0", "1 / (2 - 2)", "0 * (1 / 0)"})
    void divisionByZero(String source) {
        assertThrows(DivisionByZeroException.class, () -> Interpreter.evaluate(source, Map.of()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "1 +", "(1 + 2", "1 + 2)", "1 2", "* 3", "()", "3 (4)", "-"})
    void syntaxErrors(String source) {
        assertThrows(ExpressionSyntaxException.class, () -> Parser.parse(source));
    }

    @Test
    void allErrorsShareOneBaseClass() {
        for (String source : List.of("1 +", "x", "1 / 0")) {
            assertThrows(ExpressionException.class, () -> Interpreter.evaluate(source, Map.of()));
        }
    }

    @Test
    void overflowThrowsInsteadOfWrapping() {
        assertThrows(ArithmeticException.class,
                () -> Interpreter.evaluate("x * x", Map.of("x", 9_007_199_254_740_991L)));
    }

    @Test
    void nodesCanBeBuiltByHand() {
        Expression tree = new Divide(new Number(-9), new Number(4));
        assertEquals("(-9 / 4)", tree.toString());
        assertEquals(-2, tree.evaluate(Map.of()));
    }
}
