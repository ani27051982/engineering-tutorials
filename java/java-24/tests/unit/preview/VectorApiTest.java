package unit.preview;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java24.preview.vectorapi.VectorApiExample;
import java.util.Random;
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
    void dotDoesNotOverflowInTheLanes() {
        // 100_000 * 100_000 = 10^10 is far above Integer.MAX_VALUE, and so is MIN_VALUE squared (2^62).
        for (int n = 0; n <= 37; n++) { // vector loop only, tail only, and both
            int[] big = IntStream.range(0, n).map(i -> i % 2 == 0 ? 100_000 : -100_000).toArray();
            assertEquals(n * 10_000_000_000L, VectorApiExample.dot(big, big), "length " + n);
            for (int at = 0; at < n; at++) { // the extreme value in every lane once
                int[] extreme = new int[n];
                extreme[at] = Integer.MIN_VALUE;
                assertEquals(1L << 62, VectorApiExample.dot(extreme, extreme), "length " + n + ", index " + at);
            }
        }
    }

    @Test
    void dotMatchesScalarCodeOverTheWholeIntRange() {
        Random random = new Random(42);
        for (int n = 0; n <= 37; n++) {
            int[] a = random.ints(n).toArray();
            int[] b = random.ints(n).toArray();
            long expected = IntStream.range(0, n).mapToLong(i -> (long) a[i] * b[i]).sum();
            assertEquals(expected, VectorApiExample.dot(a, b), "length " + n);
        }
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
