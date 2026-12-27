package unit.algorithms.searching.jumpsearch;

import algorithms.searching.binarysearch.BinarySearch;
import algorithms.searching.jumpsearch.JumpSearch;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link JumpSearch}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class JumpSearchTest {

    @Test
    void edgeCases() {
        assertEquals(-1, JumpSearch.jumpSearch(List.<Integer>of(), 3));
        assertEquals(0, JumpSearch.jumpSearch(List.of(3), 3));
        assertEquals(-1, JumpSearch.jumpSearch(List.of(3), 4));
        assertEquals(-1, JumpSearch.jumpSearch(List.of(3), 2));
    }

    @Test
    void findsEveryElementOfALongList() {
        List<Integer> data = IntStream.range(0, 101).map(i -> 3 * i).boxed().toList();
        for (int i = 0; i < data.size(); i++) {
            assertEquals(i, JumpSearch.jumpSearch(data, 3 * i));
            assertEquals(-1, JumpSearch.jumpSearch(data, 3 * i + 1));
        }
        assertEquals(-1, JumpSearch.jumpSearch(data, -5));
        assertEquals(-1, JumpSearch.jumpSearch(data, 1_000));
    }

    @Test
    @DisplayName("duplicates straddling a block boundary: still the leftmost copy")
    void leftmostAcrossBlockBoundary() {
        // n = 16, step = 4: the 7s span blocks [0,4), [4,8) and [8,12)
        List<Integer> data = List.of(1, 2, 7, 7, 7, 7, 7, 7, 7, 7, 8, 9, 10, 11, 12, 13);
        assertEquals(2, JumpSearch.jumpSearch(data, 7));
        List<Integer> sevens = new ArrayList<>(Collections.nCopies(50, 7));
        assertEquals(0, JumpSearch.jumpSearch(sevens, 7));
    }

    @Test
    void agreesWithBinarySearchOnEveryTarget() {
        List<Integer> data = List.of(-4, -4, 0, 1, 1, 1, 5, 8, 8, 13, 21, 21, 21, 21, 40);
        for (int target = -6; target <= 42; target++) {
            assertEquals(BinarySearch.binarySearch(data, target), JumpSearch.jumpSearch(data, target), "target " + target);
        }
    }

    @Test
    void worksOnAnyComparable() {
        assertEquals(1, JumpSearch.jumpSearch(List.of("ant", "bee", "bee", "cat"), "bee"));
    }

    @Test
    @DisplayName("the block end does not overflow int near Integer.MAX_VALUE")
    void blockEndDoesNotOverflow() {
        // A list that computes its elements (get(i) = i), so the size costs no memory.
        List<Integer> huge = new AbstractList<>() {
            @Override
            public Integer get(int index) {
                return Objects.checkIndex(index, size());
            }

            @Override
            public int size() {
                return Integer.MAX_VALUE;
            }
        };
        assertEquals(Integer.MAX_VALUE - 1, JumpSearch.jumpSearch(huge, Integer.MAX_VALUE - 1));
        assertEquals(-1, JumpSearch.jumpSearch(huge, Integer.MAX_VALUE));
    }
}
