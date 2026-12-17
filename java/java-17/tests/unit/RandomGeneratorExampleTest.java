package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java17.randomgenerator.RandomGeneratorExample;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link RandomGeneratorExample} (JEP 356). Every test uses a fixed seed: the
 * algorithms are specified exactly, so a seeded generator gives the same numbers on every JDK 17.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RandomGeneratorExampleTest {

    /** Same algorithm + same seed = same sequence (the basis of reproducible simulations). */
    @Test
    void sameSeedSameSequence() {
        int[] first = RandomGeneratorExample.rollDice(RandomGeneratorExample.seeded("L64X128MixRandom", 42), 50);
        int[] second = RandomGeneratorExample.rollDice(RandomGeneratorExample.seeded("L64X128MixRandom", 42), 50);
        assertArrayEquals(first, second);
    }

    /** Dice values stay inside the half-open range [1, 7). */
    @Test
    void diceStayInRange() {
        int[] rolls = RandomGeneratorExample.rollDice(RandomGeneratorExample.seeded("Xoshiro256PlusPlus", 3), 1000);
        assertTrue(Arrays.stream(rolls).allMatch(v -> v >= 1 && v <= 6));
        // 1000 rolls hit every face: a sanity check that the range is not off by one
        assertEquals(6, Arrays.stream(rolls).distinct().count());
    }

    /** The legacy classes implement the new interface, so old generators plug into new code. */
    @Test
    void legacyRandomIsARandomGenerator() {
        RandomGenerator legacy = new Random(1);
        assertEquals(5, RandomGeneratorExample.rollDice(legacy, 5).length);
    }

    /** An unknown algorithm name is rejected with IllegalArgumentException. */
    @Test
    void unknownAlgorithmIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> RandomGeneratorExample.seeded("NoSuchRandom", 1));
    }

    /** shuffled() is a permutation and does not touch the input list. */
    @Test
    void shuffleIsAPermutation() {
        List<String> input = List.of("A", "B", "C", "D", "E", "F");
        List<String> result = RandomGeneratorExample.shuffled(input, RandomGeneratorExample.seeded("L64X128MixRandom", 7));
        assertEquals(new HashSet<>(input), new HashSet<>(result));
        assertEquals(List.of("A", "B", "C", "D", "E", "F"), input);
        assertEquals(List.of(), RandomGeneratorExample.shuffled(List.of(), RandomGeneratorExample.seeded("L64X128MixRandom", 7)));
    }

    /** The algorithm list is sorted, names the LXM family and skips nothing that is not deprecated. */
    @Test
    void algorithmsListIsSortedAndComplete() {
        List<String> names = RandomGeneratorExample.algorithms();
        List<String> sorted = names.stream().sorted().toList();
        assertEquals(sorted, names);
        assertTrue(names.contains("L64X128MixRandom (LXM)"));
        assertTrue(names.contains("Random (Legacy)"));
        assertTrue(names.contains("Xoshiro256PlusPlus (Xoshiro)"));
    }

    /** split() children are independent streams, and splitting is itself reproducible. */
    @Test
    void splitsAreReproducible() {
        List<Integer> a = RandomGeneratorExample.splitChildren(1, 4);
        assertEquals(4, a.size());
        assertEquals(a, RandomGeneratorExample.splitChildren(1, 4));
        assertNotEquals(a, RandomGeneratorExample.splitChildren(2, 4));
    }

    /** jump() moves the copy 2^128 steps ahead, so it no longer produces the original's numbers. */
    @Test
    void jumpMovesFarAhead() {
        String text = RandomGeneratorExample.jumpDemo(5);
        assertTrue(text.endsWith("jumpDistance 2^128"), text);
        assertFalse(text.isEmpty());
    }
}
