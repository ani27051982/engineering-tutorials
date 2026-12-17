package integration;

import algorithms.backtracking.permutations.Permutations;
import algorithms.backtracking.subsets.Subsets;
import algorithms.bitmanipulation.bitmasksubsets.BitmaskSubsets;
import algorithms.bitmanipulation.countsetbits.CountSetBits;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The backtracking power set and the bitmask power set are the same collection in different
 * orders; subset sizes follow the popcount of the mask; and every permutation of a subset of
 * distinct values is distinct.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AlgorithmsMoreSubsetsBitmaskTest {

    private static final Comparator<List<Integer>> LEXICOGRAPHIC = (a, b) -> {
        for (int i = 0; i < Math.min(a.size(), b.size()); i++) {
            int c = Integer.compare(a.get(i), b.get(i));
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(a.size(), b.size());
    };

    @Test
    void backtrackingAndBitmaskGiveTheSameSubsets() {
        Random random = new Random(41);
        for (int round = 0; round < 60; round++) {
            int[] items = random.ints(random.nextInt(11), -3, 4).toArray(); // duplicates on purpose
            List<List<Integer>> backtracking = new ArrayList<>(Subsets.subsets(items));
            List<List<Integer>> bitmask = new ArrayList<>(BitmaskSubsets.bitmaskSubsets(items));
            assertEquals(1 << items.length, backtracking.size());
            backtracking.sort(LEXICOGRAPHIC);
            bitmask.sort(LEXICOGRAPHIC);
            assertEquals(bitmask, backtracking);
        }
    }

    @Test
    void subsetSizeIsThePopcountOfItsMask() {
        int[] items = {10, 20, 30, 40, 50, 60, 70};
        List<List<Integer>> subsets = BitmaskSubsets.bitmaskSubsets(items);
        for (int mask = 0; mask < subsets.size(); mask++) {
            assertEquals(CountSetBits.countSetBits(mask), subsets.get(mask).size());
        }
    }

    @Test
    void permutationsOfEverySubsetAreDistinct() {
        for (List<Integer> subset : Subsets.subsets(new int[] {1, 2, 3, 4})) {
            int[] values = subset.stream().mapToInt(Integer::intValue).toArray();
            List<List<Integer>> perms = Permutations.permutations(values);
            long factorial = 1;
            for (int i = 2; i <= values.length; i++) {
                factorial *= i;
            }
            assertEquals(factorial, perms.size());
            assertEquals(perms.size(), new HashSet<>(perms).size());
        }
    }
}
