package regression.algorithms;

import algorithms.searching.binarysearch.BinarySearch;
import algorithms.searching.binarysearchonanswer.BinarySearchOnAnswer;
import algorithms.searching.exponentialsearch.ExponentialSearch;
import algorithms.searching.interpolationsearch.InterpolationSearch;
import algorithms.searching.jumpsearch.JumpSearch;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.AbstractList;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Named tests for searching bugs that are easy to (re)introduce. Each method name says which bug
 * it guards against; the Javadoc says what the broken version did.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class CoreSearchingNamedBugsTest {

    /** {@code items[hi] - items[lo]} is 0 when the range is all equal: ArithmeticException. */
    @Test
    void interpolationSearchAllEqualDividesByZero() {
        assertEquals(0, InterpolationSearch.interpolationSearch(Collections.nCopies(10, 4), 4));
        assertEquals(-1, InterpolationSearch.interpolationSearch(Collections.nCopies(10, 4), 5));
    }

    /**
     * Jumping while {@code items[end - 1] <= target} (instead of {@code <}) skips past the first
     * copy when duplicates straddle a block boundary.
     */
    @Test
    void jumpSearchReturnsNonLeftmostDuplicate() {
        List<Integer> data = IntStream.range(0, 25).map(i -> i < 3 ? i : (i < 20 ? 3 : i)).boxed().toList();
        assertEquals(3, JumpSearch.jumpSearch(data, 3));
    }

    /**
     * Starting the doubling at index 0 with {@code bound = 0} never moves; starting the final
     * range at {@code bound} instead of {@code bound / 2} skips index 0 or the last element.
     */
    @Test
    void exponentialSearchSkipsIndexZeroOrLast() {
        List<Integer> multiplesOfThree = IntStream.range(0, 17).map(i -> 3 * i).boxed().toList();
        assertEquals(0, ExponentialSearch.exponentialSearch(multiplesOfThree, 0));
        assertEquals(16, ExponentialSearch.exponentialSearch(multiplesOfThree, 48));
    }

    /**
     * Searching {@code [0, n + 1)} with {@code mid * mid <= n} overflows a {@code long} for n near
     * 2^53 (mid is about 2^52 at first), and the answer comes out wrong.
     */
    @Test
    void integerSqrtMidSquaredOverflows() {
        assertEquals(94_906_265L, BinarySearchOnAnswer.integerSquareRoot(9_007_199_254_740_991L));
        assertEquals(3_037_000_499L, BinarySearchOnAnswer.integerSquareRoot(Long.MAX_VALUE));
    }

    /**
     * {@code (lo + hi) / 2} overflows int when both are above 2^30, making mid negative. A
     * virtual list of 2^31 - 1 elements (no memory needed) exercises exactly that range.
     */
    @Test
    void binarySearchMidOverflow() {
        List<Integer> huge = new AbstractList<>() {
            @Override
            public Integer get(int index) {
                return index; // element i is i: sorted, distinct
            }

            @Override
            public int size() {
                return Integer.MAX_VALUE;
            }
        };
        assertEquals(Integer.MAX_VALUE - 2, BinarySearch.binarySearch(huge, Integer.MAX_VALUE - 2));
        assertEquals(Integer.MAX_VALUE - 2, ExponentialSearch.exponentialSearch(huge, Integer.MAX_VALUE - 2));
    }

    /**
     * Searching capacities from 1 instead of {@code max(weights)} returns a capacity that cannot
     * carry the heaviest package (and the greedy day count loops or undercounts).
     */
    @Test
    void shipCapacityLowerBoundBelowHeaviestPackage() {
        assertEquals(10, BinarySearchOnAnswer.shipWithinDays(new int[] {10}, 1));
        assertEquals(5, BinarySearchOnAnswer.shipWithinDays(new int[] {1, 2, 3, 4, 5}, 5));
    }

    /**
     * {@code Math.ceil((float) p / k)} rounds huge piles wrongly; the exact integer ceil
     * {@code (p + k - 1) / k} (in long, so it cannot overflow) does not.
     */
    @Test
    void kokoHoursFloatCeil() {
        assertEquals(500_000_000, BinarySearchOnAnswer.minEatingSpeed(new int[] {1_000_000_000}, 2));
        assertEquals(333_333_334, BinarySearchOnAnswer.minEatingSpeed(new int[] {1_000_000_000}, 3));
    }
}
