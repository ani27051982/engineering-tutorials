package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java21.recordpatterns.RecordPatternsExample;
import com.tutorials.java21.recordpatterns.RecordPatternsExample.Box;
import com.tutorials.java21.recordpatterns.RecordPatternsExample.Color;
import com.tutorials.java21.recordpatterns.RecordPatternsExample.ColoredPoint;
import com.tutorials.java21.recordpatterns.RecordPatternsExample.Line;
import com.tutorials.java21.recordpatterns.RecordPatternsExample.Point;
import com.tutorials.java21.recordpatterns.RecordPatternsExample.Rectangle;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link RecordPatternsExample}: nested deconstruction, null components,
 * generic records and record patterns in switch.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RecordPatternsExampleTest {

    /** A nested record pattern pulls both points' coordinates out in one step. */
    @Test
    void nestedPatternComputesManhattanLength() {
        assertEquals(7, RecordPatternsExample.manhattanLength(new Line(new Point(1, 2), new Point(4, 6))));
    }

    /** Other types and null simply do not match the pattern. */
    @Test
    void nonRecordDoesNotMatch() {
        assertEquals(-1, RecordPatternsExample.manhattanLength("not a line"));
        assertEquals(-1, RecordPatternsExample.manhattanLength(null));
    }

    /** A nested record pattern must not match a null component (and must not throw). */
    @Test
    void nullComponentMakesNestedPatternFail() {
        assertEquals(-1, RecordPatternsExample.lineWithNullStart());
    }

    /** Patterns nest three levels deep: rectangle, colored point, point. */
    @Test
    void threeLevelPattern() {
        Rectangle r = new Rectangle(new ColoredPoint(new Point(0, 10), Color.GREEN),
                new ColoredPoint(new Point(10, 0), Color.BLUE));
        assertEquals("GREEN at (0,10)", RecordPatternsExample.upperLeftColor(r));
        assertEquals("not a rectangle", RecordPatternsExample.upperLeftColor(new Point(1, 1)));
    }

    /** A generic record pattern selects the branch by the type of its content. */
    @Test
    void genericBoxPicksBranchByContentType() {
        assertEquals("box of text \"a\"", RecordPatternsExample.describeBox(new Box<>("a")));
        assertEquals("box of a number 100", RecordPatternsExample.describeBox(new Box<>(100)));
        assertEquals("box of a big number 101", RecordPatternsExample.describeBox(new Box<>(101)));
        assertEquals("box of Double", RecordPatternsExample.describeBox(new Box<>(1.0)));
    }

    /** {@code Box(String s)} does not match a null value, but the total {@code Box(var v)} does. */
    @Test
    void nullContentFallsToVarPattern() {
        assertEquals("box of nothing", RecordPatternsExample.describeBox(new Box<>(null)));
    }

    /** Pattern matching over a heterogeneous list skips what does not match. */
    @Test
    void sumOfXOverMixedList() {
        assertEquals(15, RecordPatternsExample.sumOfX(List.of(new Point(10, 0), "skip",
                new Line(new Point(2, 9), new Point(3, 9)))));
        assertEquals(0, RecordPatternsExample.sumOfX(List.of()));
    }
}
