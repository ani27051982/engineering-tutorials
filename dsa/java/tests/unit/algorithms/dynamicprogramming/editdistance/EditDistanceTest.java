package unit.algorithms.dynamicprogramming.editdistance;

import algorithms.dynamicprogramming.editdistance.EditDistance;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link EditDistance}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class EditDistanceTest {

    @Test
    void classic() {
        assertEquals(3, EditDistance.editDistance("kitten", "sitting"));
        assertEquals(5, EditDistance.editDistance("intention", "execution"));
    }

    @Test
    void emptyStrings() {
        assertEquals(0, EditDistance.editDistance("", ""));
        assertEquals(3, EditDistance.editDistance("", "abc"));
        assertEquals(3, EditDistance.editDistance("abc", ""));
    }

    @Test
    void singleOperations() {
        assertEquals(0, EditDistance.editDistance("same", "same"));
        assertEquals(1, EditDistance.editDistance("cat", "cut"));  // substitute
        assertEquals(1, EditDistance.editDistance("cat", "cats")); // insert
        assertEquals(1, EditDistance.editDistance("cats", "cat")); // delete
    }

    @Test
    void noTranspositionsAndCaseSensitive() {
        assertEquals(2, EditDistance.editDistance("ab", "ba"));
        assertEquals(1, EditDistance.editDistance("A", "a"));
    }

    @Test
    void symmetric() {
        assertEquals(EditDistance.editDistance("sunday", "saturday"), EditDistance.editDistance("saturday", "sunday"));
    }
}
