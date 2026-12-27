package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java22.unnamedvariables.UnnamedVariablesExample;
import com.tutorials.java22.unnamedvariables.UnnamedVariablesExample.Click;
import com.tutorials.java22.unnamedvariables.UnnamedVariablesExample.KeyPress;
import com.tutorials.java22.unnamedvariables.UnnamedVariablesExample.Sale;
import com.tutorials.java22.unnamedvariables.UnnamedVariablesExample.Scroll;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link UnnamedVariablesExample} (standard in Java 22, JEP 456).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class UnnamedVariablesExampleTest {

    /** Record components matched with _ are ignored, null components included. */
    @Test
    void unnamedPatternComponentsAreIgnored() {
        Map<String, Integer> totals = UnnamedVariablesExample.unitsPerProduct(List.of(
                new Sale("a", "EU", 1, 1), new Sale("b", null, 2, 0), new Sale("a", "US", 3, 5)));
        assertEquals(Map.of("a", 4, "b", 2), totals); // null region is fine: '_' matches null
    }

    /** Edge case: no sales, no totals. */
    @Test
    void emptySalesGiveEmptyTotals() {
        assertEquals(Map.of(), UnnamedVariablesExample.unitsPerProduct(List.of()));
    }

    /** A guard can use the named components while _ skips the rest; one case can list several patterns. */
    @Test
    void guardWithUnnamedComponentAndMultiPatternCase() {
        assertEquals("click outside the window", UnnamedVariablesExample.describe(new Click(-5, 0)));
        assertEquals("click", UnnamedVariablesExample.describe(new Click(0, 0)));
        assertEquals("keyboard or wheel", UnnamedVariablesExample.describe(new Scroll(1)));
        assertEquals("keyboard or wheel", UnnamedVariablesExample.describe(new KeyPress('a', true)));
    }

    /** catch (NumberFormatException _) counts what parses and skips the rest. */
    @Test
    void unnamedCatchParameter() {
        assertEquals(2, UnnamedVariablesExample.countNumbers(List.of("1", "-2", "two", "")));
    }

    /** An unnamed variable in a for header keeps its initializer side effect; n = 0 gives an empty list. */
    @Test
    void unnamedVariableInForHeader() {
        assertEquals(List.of(), UnnamedVariablesExample.copies("x", 0));
        assertEquals(List.of(7, 7), UnnamedVariablesExample.copies(7, 2));
    }

    /** Lambda parameters named _ document that they are deliberately unused. */
    @Test
    void unnamedLambdaParameters() {
        assertEquals("a,b,c", UnnamedVariablesExample.keysOf(Map.of("c", 0, "a", 0, "b", 0)));
        assertEquals("HI", UnnamedVariablesExample.firstOnly().apply("hi", null));
        assertEquals("lengths: 1 3", UnnamedVariablesExample.distinctLengths(List.of("x", "abc", "y")));
    }

    /** Turkish has its own capital of "i" (a dotted one); the result must not follow the machine. */
    @Test
    void upperCaseDoesNotDependOnTheDefaultLocale() {
        Locale original = Locale.getDefault();
        Locale.setDefault(Locale.of("tr", "TR"));
        try {
            assertEquals("HI", UnnamedVariablesExample.firstOnly().apply("hi", null));
        } finally {
            Locale.setDefault(original);
        }
    }
}
