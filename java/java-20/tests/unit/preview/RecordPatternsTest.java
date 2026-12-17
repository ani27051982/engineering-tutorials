package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java20.preview.recordpatterns.RecordPatterns;
import com.tutorials.java20.preview.recordpatterns.RecordPatterns.Box;
import com.tutorials.java20.preview.recordpatterns.RecordPatterns.Line;
import com.tutorials.java20.preview.recordpatterns.RecordPatterns.Pair;
import com.tutorials.java20.preview.recordpatterns.RecordPatterns.Point;
import com.tutorials.java20.preview.recordpatterns.RecordPatternsInLoops;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link RecordPatterns} and {@link RecordPatternsInLoops} (JEP 432, second
 * preview in Java 20): nested patterns, type-argument inference and record patterns in
 * enhanced for loops. Needs JDK 20 with the enable-preview flag, so it only runs in CI.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RecordPatternsTest {

    @Test
    void nestedPatternsDestructureALine() {
        assertEquals(7, RecordPatterns.manhattanLength(new Line(new Point(1, 1), new Point(4, 5))));
        assertEquals(-1, RecordPatterns.manhattanLength("not a line"));
        assertEquals(-1, RecordPatterns.manhattanLength(null));
    }

    @Test
    void typeArgumentsAreInferred() {
        assertEquals("JAVA!", RecordPatterns.shout(new Box<>("java")));
        // Edge case: var matches a null component; the method checks for it.
        assertEquals("(empty box)", RecordPatterns.shout(new Box<>(null)));
    }

    @Test
    void nestedGenericInference() {
        assertEquals("Ada is 36", RecordPatterns.person(new Box<>(new Pair<>("Ada", 36))));
        assertEquals("no person", RecordPatterns.person(null));
    }

    @Test
    void guardsOnRecordComponentsAreCheckedInOrder() {
        assertEquals("a degenerate line", RecordPatterns.classify(new Line(new Point(2, 2), new Point(2, 2))));
        assertEquals("a vertical line", RecordPatterns.classify(new Line(new Point(0, 0), new Point(0, 9))));
        assertEquals("a horizontal line", RecordPatterns.classify(new Line(new Point(0, 3), new Point(7, 3))));
        assertEquals("a slanted line", RecordPatterns.classify(new Line(new Point(0, 0), new Point(1, 1))));
    }

    @Test
    void otherShapesOfData() {
        assertEquals("a point at 5,6", RecordPatterns.classify(new Point(5, 6)));
        assertEquals("a box with the text hi", RecordPatterns.classify(new Box<>("hi")));
        assertEquals("a box with 42", RecordPatterns.classify(new Box<>(42)));
        assertEquals("something else", RecordPatterns.classify(3.5));
    }

    @Test
    void enhancedForDestructuresEveryElement() {
        assertEquals(2 + 12 + 30, RecordPatternsInLoops.sumOfProducts(List.of(new Point(1, 2), new Point(3, 4), new Point(5, 6))));
        assertEquals(0, RecordPatternsInLoops.sumOfProducts(List.of()));
        assertEquals(List.of("a=1", "b=2"), RecordPatternsInLoops.describePairs(List.of(new Pair<>("a", 1), new Pair<>("b", 2))));
    }

    @Test
    void nullElementInEnhancedForThrowsMatchException() {
        assertEquals("MatchException (cause NullPointerException)", RecordPatternsInLoops.loopOverNull());
    }
}
