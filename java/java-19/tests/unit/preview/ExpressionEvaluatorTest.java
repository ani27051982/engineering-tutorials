package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java19.preview.patternswitch.ExpressionEvaluator;
import com.tutorials.java19.preview.patternswitch.ExpressionEvaluator.Add;
import com.tutorials.java19.preview.patternswitch.ExpressionEvaluator.Const;
import com.tutorials.java19.preview.patternswitch.ExpressionEvaluator.Expr;
import com.tutorials.java19.preview.patternswitch.ExpressionEvaluator.Mul;
import com.tutorials.java19.preview.patternswitch.ExpressionEvaluator.Neg;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ExpressionEvaluator} (JEP 427, third preview in Java 19).
 * Needs JDK 19 with the enable-preview flag, so it only runs in CI.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ExpressionEvaluatorTest {

    @Test
    void evaluatesEveryKindOfNode() {
        Expr e = new Add(new Mul(new Const(3), new Const(4)), new Neg(new Const(2)));
        assertEquals(10, ExpressionEvaluator.eval(e));
    }

    @Test
    void multiplyingByZeroSimplifiesToZero() {
        Expr e = new Mul(new Add(new Const(7), new Const(8)), new Const(0));
        assertEquals(new Const(0), ExpressionEvaluator.simplify(e));
    }

    @Test
    void identityElementsAndDoubleNegationDisappear() {
        Expr e = new Add(new Mul(new Const(3), new Const(1)), new Neg(new Neg(new Add(new Const(4), new Const(0)))));
        Expr simple = ExpressionEvaluator.simplify(e);
        assertEquals("(3 + 4)", ExpressionEvaluator.show(simple));
        // Simplifying never changes the value.
        assertEquals(ExpressionEvaluator.eval(e), ExpressionEvaluator.eval(simple));
    }

    @Test
    void guardsOnStringsAreCheckedInOrder() {
        assertEquals("blank text", ExpressionEvaluator.classify("   "));
        assertEquals("text \"hi\"", ExpressionEvaluator.classify("hi"));
        assertEquals("expression 5", ExpressionEvaluator.classify(new Const(5)));
    }

    @Test
    void caseNullDefaultHandlesNullAndAnythingElse() {
        assertEquals("unsupported: null", ExpressionEvaluator.classify(null));
        assertEquals("unsupported: 42", ExpressionEvaluator.classify(42));
    }

    @Test
    void switchWithoutCaseNullThrowsOnNull() {
        // Error path: a pattern switch without case null keeps the old NPE behaviour.
        assertThrows(NullPointerException.class, () -> ExpressionEvaluator.kindWithoutNullCase(null));
        assertEquals("other", ExpressionEvaluator.kindWithoutNullCase("x"));
    }

    /** 1*x drops the factor, other products and negations are simplified inside. */
    @Test
    void simplifiesInsideProductsAndNegations() {
        Expr x = new Add(new Const(2), new Const(3));
        assertEquals(x, ExpressionEvaluator.simplify(new Mul(new Const(1), x)));
        assertEquals(new Mul(new Const(2), new Const(5)),
                ExpressionEvaluator.simplify(new Mul(new Add(new Const(2), new Const(0)), new Const(5))));
        assertEquals(new Neg(new Const(4)), ExpressionEvaluator.simplify(new Neg(new Mul(new Const(4), new Const(1)))));
    }

    /** Any expression is "expression" to the switch without a null case. */
    @Test
    void kindWithoutNullCaseRecognisesExpressions() {
        assertEquals("expression", ExpressionEvaluator.kindWithoutNullCase(new Const(1)));
        assertEquals("other", ExpressionEvaluator.kindWithoutNullCase("x"));
    }
}
