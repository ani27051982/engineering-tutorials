package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java11.functional.FunctionalAdditionsExample;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link FunctionalAdditionsExample}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FunctionalAdditionsExampleTest {

    /** Optional.isEmpty drives both branches. */
    @Test
    void optionalIsEmpty() {
        assertTrue(FunctionalAdditionsExample.nickname("nobody").isEmpty());
        assertEquals("ada is called Countess", FunctionalAdditionsExample.describeNickname("ada"));
        assertEquals("x has no nickname", FunctionalAdditionsExample.describeNickname("x"));
    }

    /** Predicate.not removes blank entries and keeps order. */
    @Test
    void predicateNot() {
        assertEquals(List.of("a", " b "), FunctionalAdditionsExample.nonBlank(List.of("", "a", "\t", " b ")));
        assertEquals(List.of(), FunctionalAdditionsExample.nonBlank(List.of()));
    }

    /** toArray(IntFunction) gives a String[] with the elements. */
    @Test
    void toArrayWithGenerator() {
        String[] array = FunctionalAdditionsExample.toArray(List.of("a", "b"));
        assertArrayEquals(new String[] {"a", "b"}, array);
        assertEquals(String[].class, array.getClass());
        assertEquals(0, FunctionalAdditionsExample.toArray(Set.of()).length);
    }

    /** asMatchPredicate is whole-string; asPredicate is "find anywhere". */
    @Test
    void matchPredicateVersusPredicate() {
        List<String> inputs = List.of("42", "x42", "", "4 2");
        assertEquals(List.of("42"), FunctionalAdditionsExample.fullyNumeric(inputs));
        assertEquals(List.of("42", "x42", "4 2"), FunctionalAdditionsExample.containsDigits(inputs));
    }
}
