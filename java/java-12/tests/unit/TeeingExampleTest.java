package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java12.collectors.TeeingExample;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link TeeingExample}: one-pass aggregates, empty input and error paths.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TeeingExampleTest {

    /** Average from sum and count. */
    @Test
    void average() {
        assertEquals(5.0, TeeingExample.average(List.of(2, 4, 9)));
        assertEquals(0.0, TeeingExample.average(List.of()));
    }

    /** Min and max in one pass; works on a one-shot stream. */
    @Test
    void range() {
        assertEquals(Optional.of(new TeeingExample.Range(-3, 8)), TeeingExample.range(Stream.of(4, -3, 8)));
        assertEquals(Optional.of(new TeeingExample.Range(7, 7)), TeeingExample.range(Stream.of(7)));
        assertEquals(Optional.empty(), TeeingExample.range(Stream.empty()));
    }

    /** Range rejects min greater than max. */
    @Test
    void rangeValidates() {
        assertThrows(IllegalArgumentException.class, () -> new TeeingExample.Range(2, 1));
    }

    /** Count and filtered list together. */
    @Test
    void passReport() {
        assertEquals("1 of 2 passed: [x]", TeeingExample.passReport(List.of("x", "y"), List.of(50, 49), 50));
        assertEquals("0 of 0 passed: []", TeeingExample.passReport(List.of(), List.of(), 50));
        assertThrows(IllegalArgumentException.class, () -> TeeingExample.passReport(List.of("x"), List.of(), 1));
    }

    /** Total plus the big orders. */
    @Test
    void orderSummary() {
        assertEquals("total=1200 big=[250,900]", TeeingExample.orderSummary(List.of(10, 250, 40, 900), 100));
        assertEquals("total=0 big=[]", TeeingExample.orderSummary(List.of(), 100));
    }

    /** Range exposes its bounds, and equal ranges hash alike. */
    @Test
    void rangeAccessorsAndHashCode() {
        TeeingExample.Range r = new TeeingExample.Range(2, 9);
        assertEquals(2, r.min());
        assertEquals(9, r.max());
        assertEquals(new TeeingExample.Range(2, 9).hashCode(), r.hashCode());
    }
}
