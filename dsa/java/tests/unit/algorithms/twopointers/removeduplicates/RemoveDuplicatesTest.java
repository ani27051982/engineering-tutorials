package unit.algorithms.twopointers.removeduplicates;

import algorithms.twopointers.removeduplicates.RemoveDuplicates;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link RemoveDuplicates}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RemoveDuplicatesTest {

    @Test
    void removeDuplicates() {
        assertEquals(List.of(0, 1, 2, 3, 4), RemoveDuplicates.removeDuplicates(List.of(0, 0, 1, 1, 1, 2, 2, 3, 3, 4)));
        assertEquals(List.of(), RemoveDuplicates.removeDuplicates(List.<Integer>of()));
        assertEquals(List.of(-1), RemoveDuplicates.removeDuplicates(List.of(-1, -1, -1)));
    }

    @Test
    void inputIsNotModified() {
        List<Integer> input = new ArrayList<>(List.of(1, 1, 2));
        RemoveDuplicates.removeDuplicates(input);
        assertEquals(List.of(1, 1, 2), input);
    }
}
