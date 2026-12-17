package unit.preview;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java24.preview.vectorapi.VectorApiExample;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link VectorApiExample} (JEP 489, INCUBATOR in Java 24, ninth incubator). The
 * vector code must give exactly the scalar result for every array length, including lengths that
 * are not a multiple of the hardware lane count (the scalar "tail" loop handles those).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class VectorApiTest {

    @Test
    void addMatchesScalarCodeForEveryLength() {
        for (int n = 0; n <= 37; n++) { // covers lengths below, at and above any lane count
            int[] a = IntStream.range(0, n).toArray();
            int[] b = IntStream.range(0, n).map(i -> i * 3).toArray();
            int[] expected = IntStream.range(0, n).map(i -> a[i] + b[i]).toArray();
            assertArrayEquals(expected, VectorApiExample.add(a, b), "length " + n);
        }
    }

    @Test
    void dotMatchesScalarCode() {
        int[] a = IntStream.rangeClosed(1, 100).toArray();
        long expected = IntStream.rangeClosed(1, 100).mapToLong(i -> (long) i * i).sum();
        assertEquals(expected, VectorApiExample.dot(a, a));
    }

    @Test
    void emptyArraysGiveZero() {
        assertEquals(0, VectorApiExample.dot(new int[0], new int[0]));
    }

    @Test
    void mismatchedLengthsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> VectorApiExample.add(new int[2], new int[3]));
        assertThrows(IllegalArgumentException.class, () -> VectorApiExample.dot(new int[2], new int[3]));
    }
}
