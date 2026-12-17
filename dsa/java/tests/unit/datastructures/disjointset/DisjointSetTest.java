package unit.datastructures.disjointset;

import datastructures.disjointset.DisjointSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link DisjointSet}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DisjointSetTest {

    @Test
    void singletons() {
        DisjointSet s = new DisjointSet(3);
        assertEquals(3, s.count());
        assertEquals(1, s.find(1));
        assertEquals(1, s.sizeOf(2));
        assertFalse(s.connected(0, 2));
        assertEquals(List.of(List.of(0), List.of(1), List.of(2)), s.groups());
        DisjointSet empty = new DisjointSet(0);
        assertEquals(0, empty.count());
        assertEquals(List.of(), empty.groups());
        assertThrows(IllegalArgumentException.class, () -> new DisjointSet(-1));
    }

    @Test
    void unionAndQueries() {
        DisjointSet s = new DisjointSet(6);
        assertTrue(s.union(0, 1));
        assertTrue(s.union(4, 5));
        assertTrue(s.union(1, 5));
        assertFalse(s.union(0, 4));
        assertTrue(s.connected(0, 5));
        assertFalse(s.connected(2, 3));
        assertEquals(4, s.sizeOf(5));
        assertEquals(3, s.count());
        assertEquals(List.of(List.of(0, 1, 4, 5), List.of(2), List.of(3)), s.groups());
    }

    @Test
    @DisplayName("out-of-range elements throw and change nothing")
    void errors() {
        DisjointSet s = new DisjointSet(2);
        assertThrows(IndexOutOfBoundsException.class, () -> s.find(2));
        assertThrows(IndexOutOfBoundsException.class, () -> s.find(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> s.union(0, 2));
        assertThrows(IndexOutOfBoundsException.class, () -> s.connected(5, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> s.sizeOf(9));
        assertEquals(2, s.count());
    }

    @Test
    @DisplayName("a long chain of unions stays shallow (no stack overflow, fast finds)")
    void longChain() {
        int n = 200_000;
        DisjointSet s = new DisjointSet(n);
        for (int i = 1; i < n; i++) {
            s.union(i - 1, i);
        }
        assertEquals(1, s.count());
        assertEquals(n, s.sizeOf(n / 2));
        assertEquals(s.find(0), s.find(n - 1));
    }

    @Test
    @DisplayName("random unions agree with a naive label array")
    void matchesNaiveLabels() {
        Random random = new Random(4);
        int n = 50;
        DisjointSet s = new DisjointSet(n);
        int[] label = new int[n];
        for (int i = 0; i < n; i++) {
            label[i] = i;
        }
        for (int step = 0; step < 200; step++) {
            int a = random.nextInt(n);
            int b = random.nextInt(n);
            boolean separate = label[a] != label[b];
            assertEquals(separate, s.union(a, b));
            int from = label[b];
            for (int i = 0; i < n; i++) {
                if (label[i] == from) {
                    label[i] = label[a];
                }
            }
            for (int q = 0; q < 10; q++) {
                int x = random.nextInt(n);
                int y = random.nextInt(n);
                assertEquals(label[x] == label[y], s.connected(x, y));
            }
        }
    }
}
