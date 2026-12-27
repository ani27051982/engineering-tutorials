package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import behavioral.interpreter.ExpressionSyntaxException;
import behavioral.interpreter.Interpreter;
import behavioral.interpreter.Parser;
import behavioral.templatemethod.CsvExporter;
import behavioral.templatemethod.DataExporter;
import behavioral.templatemethod.ExportException;
import behavioral.visitor.Food;
import behavioral.visitor.ShoppingCart;
import behavioral.visitor.TaxVisitor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Template Method, Visitor and Interpreter bugs that are easy to reintroduce.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehavioralGof3NamedBugRegressionTest {

    @Test
    void csvQuoteInsideAValueMustBeDoubled() {
        // Bug: wrapping the value in quotes without doubling the inner ones ended the field early.
        assertEquals(List.of("\"5\"\" disk\""), new CsvExporter(List.of("q"), false).export(List.of(List.of("5\" disk"))).lines());
    }

    @Test
    void rowWidthMismatchMustFailBeforeOpen() {
        // Bug: validating inside the row loop wrote the header and the first rows, then failed.
        List<String> calls = new ArrayList<>();
        DataExporter spy = new DataExporter(List.of("a", "b")) {
            @Override
            protected List<String> headerLines(List<String> columns) {
                calls.add("header");
                return List.of("h");
            }

            @Override
            protected String formatRow(List<String> row) {
                calls.add("row");
                return String.join(",", row);
            }
        };
        assertThrows(ExportException.class, () -> spy.export(List.of(List.of("1", "2"), List.of("3"))));
        assertEquals(List.of(), calls);
    }

    @Test
    void taxIsRoundedPerItemNotOnTheTotal() {
        // Bug: summing exact taxes and rounding once gave 1 cent for two 10-cent food items, not 2.
        TaxVisitor tax = new TaxVisitor();
        new ShoppingCart().add(new Food("Gum", 10, 5)).add(new Food("Mint", 10, 5)).accept(tax);
        assertEquals(2, tax.totalCents());
    }

    @Test
    void subtractionIsLeftAssociative() {
        // Bug: right recursion (term ("-" expression)?) made 10 - 3 - 2 equal 9.
        assertEquals("((10 - 3) - 2)", Parser.parse("10 - 3 - 2").toString());
        assertEquals(5, Interpreter.evaluate("10 - 3 - 2", Map.of()));
        assertEquals(8, Interpreter.evaluate("64 / 4 / 2", Map.of()));
    }

    @Test
    void divisionTruncatesTowardZeroNotFloor() {
        // Bug: Math.floorDiv (or Python's //) gives -4 for -7 / 2; every language here truncates to -3.
        assertEquals(-3, Interpreter.evaluate("-7 / 2", Map.of()));
        assertEquals(-3, Interpreter.evaluate("7 / -2", Map.of()));
    }

    @Test
    void hugeInputIsASyntaxErrorNotAStackOverflow() {
        // Bug: parser and tree recurse, so 100,000 "(" or a very long sum ended in StackOverflowError.
        for (String source : List.of("(".repeat(100_000) + "1" + ")".repeat(100_000),
                "-".repeat(100_000) + "1", "1" + "+1".repeat(100_000))) {
            assertThrows(ExpressionSyntaxException.class, () -> Interpreter.evaluate(source, Map.of()));
        }
    }

    @Test
    void nestingAndTokenLimitsAreInclusive() {
        assertEquals(1, Interpreter.evaluate("(".repeat(100) + "1" + ")".repeat(100), Map.of()));
        assertThrows(ExpressionSyntaxException.class, () -> Parser.parse("(".repeat(101) + "1" + ")".repeat(101)));
        assertEquals(1, Interpreter.evaluate("-".repeat(100) + "1", Map.of()));
        assertThrows(ExpressionSyntaxException.class, () -> Parser.parse("-".repeat(50) + "(".repeat(51) + "1" + ")".repeat(51)));
        assertEquals(500, Interpreter.evaluate("1" + "+1".repeat(499), Map.of())); // 999 tokens
        assertThrows(ExpressionSyntaxException.class, () -> Parser.parse("1" + "+1".repeat(500))); // 1001 tokens
        assertEquals(2, Interpreter.evaluate("(1)+(1)", Map.of())); // closed groups do not add up
        assertEquals(150, Interpreter.evaluate("(1)" + "+(1)".repeat(149), Map.of()));
    }

    @Test
    void leadingZerosDoNotMakeALiteralTooLarge() {
        // Bug: counting digits rejected 00000000000000001 (17 digits, value 1).
        assertEquals(1, Interpreter.evaluate("00000000000000001", Map.of()));
        assertThrows(ExpressionSyntaxException.class, () -> Parser.parse("0009007199254740992"));
    }
}
