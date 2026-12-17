package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java19.preview.recordpatterns.RecordPatterns;
import com.tutorials.java19.preview.recordpatterns.RecordPatterns.Box;
import com.tutorials.java19.preview.recordpatterns.RecordPatterns.Color;
import com.tutorials.java19.preview.recordpatterns.RecordPatterns.ColoredPoint;
import com.tutorials.java19.preview.recordpatterns.RecordPatterns.Point;
import com.tutorials.java19.preview.recordpatterns.RecordPatterns.Rectangle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link RecordPatterns} (JEP 405, preview in Java 19).
 * Needs JDK 19 with the enable-preview flag, so it only runs in CI.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RecordPatternsTest {

    private static final Rectangle RECT = new Rectangle(
            new ColoredPoint(new Point(1, 5), Color.RED),
            new ColoredPoint(new Point(4, 1), Color.BLUE));

    @Test
    void aPointIsTakenApartIntoItsComponents() {
        assertEquals(7, RecordPatterns.sumIfPoint(new Point(3, 4)));
    }

    @Test
    void nonPointsAndNullDoNotMatch() {
        // Edge cases: another type, and null (a record pattern never matches null).
        assertEquals(0, RecordPatterns.sumIfPoint("text"));
        assertEquals(0, RecordPatterns.sumIfPoint(null));
    }

    @Test
    void nestedPatternsReachThreeLevelsDown() {
        assertEquals("RED at (1,5)", RecordPatterns.upperLeftColor(RECT));
        assertEquals("not a rectangle", RecordPatterns.upperLeftColor(new Point(1, 1)));
    }

    @Test
    void areaUsesEveryLeafOfTheNestedPattern() {
        assertEquals(12, RecordPatterns.area(RECT));
    }

    @ParameterizedTest
    @CsvSource({
        "0, 0, origin",
        "2, 3, first quadrant",
        "-2, 3, second quadrant",
        "1, -1, 'elsewhere (1,-1)'",
        "-3, -3, 'elsewhere (-3,-3)'"
    })
    void guardsPickTheQuadrant(int x, int y, String expected) {
        assertEquals(expected, RecordPatterns.quadrant(new Point(x, y)));
    }

    @Test
    void colouredPointsDelegateToThePointCase() {
        assertEquals("GREEN first quadrant",
                RecordPatterns.quadrant(new ColoredPoint(new Point(5, 5), Color.GREEN)));
        assertEquals("not a point", RecordPatterns.quadrant("nope"));
    }

    @Test
    void genericRecordPatternWithExplicitTypeArgument() {
        assertEquals(6, RecordPatterns.lengthOfBoxedString(new Box<>("record")));
        // A null component still matches var s; the method guards against it.
        assertEquals(-1, RecordPatterns.lengthOfBoxedString(new Box<>(null)));
    }
}
