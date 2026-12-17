package unit.algorithms.searching.binarysearchonanswer;

import algorithms.searching.binarysearchonanswer.BinarySearchOnAnswer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link BinarySearchOnAnswer}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BinarySearchOnAnswerTest {

    @Test
    void integerSquareRoot() {
        assertEquals(0, BinarySearchOnAnswer.integerSquareRoot(0));
        assertEquals(1, BinarySearchOnAnswer.integerSquareRoot(3));
        assertEquals(2, BinarySearchOnAnswer.integerSquareRoot(4));
        assertEquals(31, BinarySearchOnAnswer.integerSquareRoot(1023));
        assertEquals(3_037_000_499L, BinarySearchOnAnswer.integerSquareRoot(Long.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> BinarySearchOnAnswer.integerSquareRoot(-1));
    }

    @Test
    void shipWithinDaysFindsTheSmallestCapacity() {
        assertEquals(15, BinarySearchOnAnswer.shipWithinDays(new int[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10}, 5));
        assertEquals(6, BinarySearchOnAnswer.shipWithinDays(new int[] {3, 2, 2, 4, 1, 4}, 3));
        assertEquals(10, BinarySearchOnAnswer.shipWithinDays(new int[] {10}, 1), "never below the heaviest package");
        assertEquals(9, BinarySearchOnAnswer.shipWithinDays(new int[] {9, 1, 1}, 3), "never below the heaviest package");
        assertEquals(15, BinarySearchOnAnswer.shipWithinDays(new int[] {1, 2, 3, 4, 5}, 1), "one day: the sum");
    }

    @Test
    void shipWithinDaysHandlesSumsAboveIntRange() {
        int[] heavy = new int[4];
        Arrays.fill(heavy, 1_000_000_000);
        assertEquals(4_000_000_000L, BinarySearchOnAnswer.shipWithinDays(heavy, 1));
        assertEquals(2_000_000_000L, BinarySearchOnAnswer.shipWithinDays(heavy, 2));
    }

    @Test
    void shipWithinDaysRejectsInvalidInput() {
        assertThrows(IllegalArgumentException.class, () -> BinarySearchOnAnswer.shipWithinDays(new int[] {}, 1));
        assertThrows(IllegalArgumentException.class, () -> BinarySearchOnAnswer.shipWithinDays(new int[] {1, 2}, 0));
        assertThrows(IllegalArgumentException.class, () -> BinarySearchOnAnswer.shipWithinDays(new int[] {1, 0}, 2));
        assertThrows(IllegalArgumentException.class, () -> BinarySearchOnAnswer.shipWithinDays(new int[] {1, -3}, 2));
    }

    @Test
    void shipWithinDaysMatchesBruteForce() {
        Random random = new Random(21);
        for (int trial = 0; trial < 100; trial++) {
            int[] weights = random.ints(1 + random.nextInt(8), 1, 10).toArray();
            int days = 1 + random.nextInt(weights.length + 1);
            long capacity = Arrays.stream(weights).max().getAsInt();
            while (!fitsInDays(weights, capacity, days)) {
                capacity++; // brute force: try every capacity from the heaviest package up
            }
            assertEquals(capacity, BinarySearchOnAnswer.shipWithinDays(weights, days), Arrays.toString(weights) + " in " + days);
        }
    }

    private static boolean fitsInDays(int[] weights, long capacity, int days) {
        int used = 1;
        long load = 0;
        for (int w : weights) {
            if (load + w > capacity) {
                used++;
                load = 0;
            }
            load += w;
        }
        return used <= days;
    }

    @Test
    void minEatingSpeedFindsTheSlowestSufficientSpeed() {
        assertEquals(4, BinarySearchOnAnswer.minEatingSpeed(new int[] {3, 6, 7, 11}, 8));
        assertEquals(30, BinarySearchOnAnswer.minEatingSpeed(new int[] {30, 11, 23, 4, 20}, 5));
        assertEquals(23, BinarySearchOnAnswer.minEatingSpeed(new int[] {30, 11, 23, 4, 20}, 6));
        assertEquals(1, BinarySearchOnAnswer.minEatingSpeed(new int[] {1}, 1));
        assertEquals(1, BinarySearchOnAnswer.minEatingSpeed(new int[] {5, 5}, 100), "plenty of time");
    }

    @Test
    void minEatingSpeedOnHugePilesUsesExactIntegerCeil() {
        assertEquals(500_000_000, BinarySearchOnAnswer.minEatingSpeed(new int[] {1_000_000_000}, 2));
        assertEquals(Integer.MAX_VALUE, BinarySearchOnAnswer.minEatingSpeed(new int[] {Integer.MAX_VALUE, Integer.MAX_VALUE}, 2));
        assertEquals(1, BinarySearchOnAnswer.minEatingSpeed(new int[] {Integer.MAX_VALUE}, Integer.MAX_VALUE));
    }

    @Test
    void minEatingSpeedRejectsInvalidInput() {
        assertThrows(IllegalArgumentException.class, () -> BinarySearchOnAnswer.minEatingSpeed(new int[] {}, 3));
        assertThrows(IllegalArgumentException.class, () -> BinarySearchOnAnswer.minEatingSpeed(new int[] {3, 4}, 1));
        assertThrows(IllegalArgumentException.class, () -> BinarySearchOnAnswer.minEatingSpeed(new int[] {3, 0}, 5));
    }
}
