package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java15.records.RecordsExample;
import com.tutorials.java15.records.RecordsExample.Money;
import com.tutorials.java15.records.RecordsExample.Point;
import com.tutorials.java15.records.RecordsExample.Range;
import com.tutorials.java15.records.RecordsExample.Scores;
import java.lang.reflect.Modifier;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link RecordsExample} (PREVIEW in Java 15): generated members, compact
 * constructors (validation and normalisation), defensive copies, local records and reflection.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RecordsExampleTest {

    @Test
    void generatedAccessorsEqualsHashCodeToString() {
        Point p = new Point(1, 2);
        assertEquals(1, p.x());
        assertEquals(2, p.y());
        assertEquals(new Point(1, 2), p);
        assertEquals(new Point(1, 2).hashCode(), p.hashCode());
        assertNotEquals(new Point(2, 1), p);
        assertEquals("Point[x=1, y=2]", p.toString());
    }

    @Test
    void recordsAreFinalWithFinalFields() throws NoSuchFieldException {
        assertTrue(Modifier.isFinal(Point.class.getModifiers()));
        assertTrue(Modifier.isFinal(Point.class.getDeclaredField("x").getModifiers()));
        assertEquals(Record.class, Point.class.getSuperclass());
    }

    @Test
    void staticMembersAndInstanceMethods() {
        assertEquals(new Point(0, 0), Point.ORIGIN);
        assertEquals(new Point(5, 5), Point.diagonal(5));
        assertEquals(7, Point.ORIGIN.distanceTo(new Point(-3, 4)));
    }

    @Test
    void compactConstructorValidates() {
        assertEquals(1, new Range(3, 3).length());
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new Range(2, 1));
        assertEquals("low (2) must not exceed high (1)", e.getMessage());
    }

    @Test
    void compactConstructorNormalises() {
        assertEquals("USD", new Money(1, "usd").currency());
        assertEquals(new Money(1, "USD"), new Money(1, "usd"));
        assertThrows(NullPointerException.class, () -> new Money(1, null));
    }

    @Test
    void recordsCanImplementInterfaces() {
        assertTrue(new Money(1, "EUR").compareTo(new Money(1, "USD")) < 0);
        assertTrue(new Money(9, "USD").compareTo(new Money(1, "USD")) > 0);
    }

    @Test
    void arrayComponentIsCopiedInAndOut() {
        int[] raw = {1, 2};
        Scores scores = new Scores("x", raw);
        raw[0] = 100;
        int[] read = scores.scores();
        read[1] = 100;
        assertArrayEquals(new int[]{1, 2}, scores.scores());
    }

    /** Arrays are compared by reference in the generated equals: a common mistake. */
    @Test
    void arrayComponentsBreakValueEquality() {
        assertNotEquals(new Scores("x", new int[]{1}), new Scores("x", new int[]{1}));
    }

    @Test
    void localRecordSortsByLengthThenName() {
        assertEquals(List.of("ccc:3", "aa:2", "bb:2"), RecordsExample.longestWords(List.of("bb", "ccc", "aa")));
        assertEquals(List.of(), RecordsExample.longestWords(List.of()));
    }

    @Test
    void reflectionListsComponents() {
        assertEquals(List.of("low:int", "high:int"), RecordsExample.componentNames(Range.class));
        assertThrows(IllegalArgumentException.class, () -> RecordsExample.componentNames(String.class));
    }
}
