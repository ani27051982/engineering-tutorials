package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.tutorials.java21.shuffle.ShuffleExample;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ShuffleExample}: reproducible, a permutation, input untouched.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ShuffleExampleTest {

    private static final List<Integer> ITEMS = List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);

    /** A seeded RandomGenerator makes the shuffle reproducible. */
    @Test
    void sameSeedSameOrder() {
        assertEquals(ShuffleExample.shuffledCopy(ITEMS, 7), ShuffleExample.shuffledCopy(ITEMS, 7));
    }

    /** Different seeds give different orders (checked for these two seeds). */
    @Test
    void differentSeedsUsuallyDiffer() {
        assertNotEquals(ShuffleExample.shuffledCopy(ITEMS, 1), ShuffleExample.shuffledCopy(ITEMS, 2));
    }

    /** Shuffling never loses or duplicates elements. */
    @Test
    void resultIsAPermutation() {
        List<Integer> sorted = new ArrayList<>(ShuffleExample.shuffledCopy(ITEMS, 3));
        Collections.sort(sorted);
        assertEquals(ITEMS, sorted);
    }

    /** Edge case: an empty list. */
    @Test
    void emptyListStaysEmpty() {
        assertEquals(List.of(), ShuffleExample.shuffledCopy(List.of(), 3));
    }
}
