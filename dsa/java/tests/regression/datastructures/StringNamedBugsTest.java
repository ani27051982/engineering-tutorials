package regression.datastructures;

import datastructures.string.StringFunctions;
import datastructures.string.TextBuilder;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Named regression tests for the string lessons.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class StringNamedBugsTest {

    /** Growth was only checked in append(), so a long insert() overflowed the buffer. */
    @Test
    void stringBuilderInsertTriggersGrowth() {
        TextBuilder b = new TextBuilder();
        b.append("ab");
        b.insert(1, "x".repeat(40));
        assertEquals(64, b.capacity());
        assertEquals(42, b.length());
        assertEquals("a" + "x".repeat(40) + "b", b.toString());
    }

    /** Skipping counts of 1 ("3ab2c") made the output undecodable. */
    @Test
    void rleEncodeWritesCountOne() {
        assertEquals("3a1b2c", StringFunctions.rleEncode("aaabcc"));
        assertEquals("1x", StringFunctions.rleEncode("x"));
    }

    /** Reading one digit per run turned "12a" into "1" + "2a". */
    @Test
    void rleDecodeMultiDigitCounts() {
        assertEquals("a".repeat(12), StringFunctions.rleDecode("12a"));
        assertEquals("b".repeat(105) + "c", StringFunctions.rleDecode("105b1c"));
        assertEquals("a".repeat(12), StringFunctions.rleDecode(StringFunctions.rleEncode("a".repeat(12))));
    }

    /** {@code split(" ")} keeps empty strings between repeated spaces, giving double spaces. */
    @Test
    void reverseWordsCollapsesMultipleSpaces() {
        assertEquals("c b a", StringFunctions.reverseWords("  a   b c  "));
        assertEquals("", StringFunctions.reverseWords("    "));
    }
}
