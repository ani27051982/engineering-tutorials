package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java21.stringapis.StringApisExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StringApisExample}: bounded indexOf, splitWithDelimiters and
 * StringBuilder.repeat, including their error paths.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StringApisExampleTest {

    /** indexOf(ch, from, to) ignores matches outside [from, to). */
    @Test
    void indexOfSearchesOnlyInsideTheWindow() {
        assertEquals(4, StringApisExample.indexOfWithin("hello world", 'o', 5));
        assertEquals(-1, StringApisExample.indexOfWithin("hello world", 'o', 4)); // end is exclusive
    }

    /** Error path: unlike indexOf(ch, from), a bad range throws. */
    @Test
    void indexOfWithIllegalRangeThrows() {
        assertThrows(StringIndexOutOfBoundsException.class, () -> StringApisExample.indexOfWithin("abc", 'a', 4));
        assertThrows(StringIndexOutOfBoundsException.class, () -> "abc".indexOf('a', 2, 1));
    }

    /** splitWithDelimiters returns the delimiters as separate tokens. */
    @Test
    void tokenizeKeepsOperators() {
        assertArrayEquals(new String[] {"1", "+", "22", "/", "3"}, StringApisExample.tokenize("1+22/3"));
    }

    /** Edge case: no delimiter means one token. */
    @Test
    void tokenizeWithoutOperatorsReturnsWholeString() {
        assertArrayEquals(new String[] {"42"}, StringApisExample.tokenize("42"));
    }

    /** Two adjacent delimiters produce an empty token between them. */
    @Test
    void consecutiveDelimitersYieldEmptyText() {
        assertArrayEquals(new String[] {"a", ";", "", ";", "b"}, StringApisExample.splitKeepingSeparators("a;;b"));
    }

    /** StringBuilder.repeat appends a char or a sequence n times, n = 0 included. */
    @Test
    void repeatBuildsBordersAndSequences() {
        assertEquals("++", StringApisExample.border(0));
        assertEquals("+---+", StringApisExample.border(3));
        assertEquals("xyxy", StringApisExample.repeatSequence("xy", 2));
        assertEquals("", StringApisExample.repeatSequence("xy", 0));
    }

    /** Error path: a negative count is rejected. */
    @Test
    void repeatRejectsNegativeCount() {
        assertThrows(IllegalArgumentException.class, () -> StringApisExample.border(-1));
    }
}
