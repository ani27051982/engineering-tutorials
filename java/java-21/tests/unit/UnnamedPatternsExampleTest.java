package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java21.unnamed.UnnamedPatternsExample;
import com.tutorials.java21.unnamed.UnnamedPatternsExample.Circle;
import com.tutorials.java21.unnamed.UnnamedPatternsExample.Point;
import com.tutorials.java21.unnamed.UnnamedPatternsExample.Square;
import com.tutorials.java21.unnamed.UnnamedPatternsExample.Triangle;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link UnnamedPatternsExample} (PREVIEW in Java 21, JEP 443).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class UnnamedPatternsExampleTest {

    /** catch (NumberFormatException _) when the exception itself is not needed. */
    @Test
    void unnamedCatchParameter() {
        assertEquals(5, UnnamedPatternsExample.parseOr("5", 0));
        assertEquals(-1, UnnamedPatternsExample.parseOr("five", -1));
        assertEquals(-1, UnnamedPatternsExample.parseOr(null, -1)); // parseInt(null) throws NumberFormatException
    }

    /** for (var _ : list) counts elements without an unused variable. */
    @Test
    void unnamedLoopVariable() {
        assertEquals(0, UnnamedPatternsExample.count(List.of()));
        assertEquals(4, UnnamedPatternsExample.count(List.of(1, 2, 3, 4)));
    }

    /** The unnamed pattern {@code _} matches anything, including a null component. */
    @Test
    void unnamedPatternIgnoresSecondComponent() {
        assertEquals(9, UnnamedPatternsExample.xOf(new Point(9, -9)));
        assertEquals(-1, UnnamedPatternsExample.xOf(null));
    }

    /** Several patterns share one case when their bindings are unnamed. */
    @Test
    void multiplePatternsInOneCase() {
        assertEquals("round", UnnamedPatternsExample.kind(new Circle(2)));
        assertEquals("angular", UnnamedPatternsExample.kind(new Square(2)));
        assertEquals("angular", UnnamedPatternsExample.kind(new Triangle(1, 1, 1)));
    }

    /** var _ = it.next() keeps the side effect while ignoring the value. */
    @Test
    void unnamedLocalVariableKeepsSideEffect() {
        assertEquals(List.of(1, 3), UnnamedPatternsExample.firstOfEachPair(List.of(1, 2, 3, 4, 5)));
    }

    /** (k, _) -> ... in a lambda that ignores its second parameter. */
    @Test
    void unnamedLambdaParameter() {
        assertEquals("xyz", UnnamedPatternsExample.keys(Map.of("z", 1, "x", 2, "y", 3)));
    }
}
