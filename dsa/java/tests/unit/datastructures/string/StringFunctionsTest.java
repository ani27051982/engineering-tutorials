package unit.datastructures.string;

import datastructures.string.StringFunctions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link StringFunctions}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StringFunctionsTest {

    @Test
    void reverseWords() {
        assertEquals("blue is sky the", StringFunctions.reverseWords("the sky is blue"));
        assertEquals("world hello", StringFunctions.reverseWords("  hello   world  "));
        assertEquals("", StringFunctions.reverseWords(""));
        assertEquals("one", StringFunctions.reverseWords("one"));
        assertEquals("b\ta a", StringFunctions.reverseWords("a b\ta")); // a tab is not a separator
    }

    @Test
    void isAnagram() {
        assertTrue(StringFunctions.isAnagram("listen", "silent"));
        assertTrue(StringFunctions.isAnagram("", ""));
        assertFalse(StringFunctions.isAnagram("Listen", "silent")); // case-sensitive
        assertFalse(StringFunctions.isAnagram("a b", "ab")); // spaces count
        assertFalse(StringFunctions.isAnagram("aab", "abb"));
        assertTrue(StringFunctions.isAnagram("a!b", "b!a"));
    }

    @Test
    void rleEncode() {
        assertEquals("", StringFunctions.rleEncode(""));
        assertEquals("3a1b2c", StringFunctions.rleEncode("aaabcc"));
        assertEquals("12a", StringFunctions.rleEncode("a".repeat(12)));
        assertEquals("1a1A", StringFunctions.rleEncode("aA"));
        assertThrows(IllegalArgumentException.class, () -> StringFunctions.rleEncode("a1"));
    }

    @Test
    void rleDecode() {
        assertEquals("", StringFunctions.rleDecode(""));
        assertEquals("aaabcc", StringFunctions.rleDecode("3a1b2c"));
        assertEquals("aaa", StringFunctions.rleDecode("2a1a"));
        assertEquals("  ", StringFunctions.rleDecode("2 "));
    }

    @Test
    @DisplayName("malformed codes are rejected")
    void rleDecodeErrors() {
        for (String bad : new String[] {"a", "3a2", "0a", "03a", "2a0b", "12", "99999999999a"}) {
            assertThrows(IllegalArgumentException.class, () -> StringFunctions.rleDecode(bad), bad);
        }
    }

    @Test
    @DisplayName("decode(encode(s)) == s for random digit-free strings")
    void rleRoundTrip() {
        Random random = new Random(6);
        for (int round = 0; round < 300; round++) {
            StringBuilder s = new StringBuilder();
            for (int i = random.nextInt(40); i > 0; i--) {
                s.append("aab c!".charAt(random.nextInt(6)));
            }
            assertEquals(s.toString(), StringFunctions.rleDecode(StringFunctions.rleEncode(s.toString())));
        }
    }

    @Test
    void longestCommonPrefix() {
        assertEquals("fl", StringFunctions.longestCommonPrefix(List.of("flower", "flow", "flight")));
        assertEquals("", StringFunctions.longestCommonPrefix(List.of("dog", "racecar")));
        assertEquals("", StringFunctions.longestCommonPrefix(List.of()));
        assertEquals("same", StringFunctions.longestCommonPrefix(List.of("same", "same")));
        assertEquals("", StringFunctions.longestCommonPrefix(List.of("abc", "")));
        assertEquals("", StringFunctions.longestCommonPrefix(List.of("Ab", "ab")));
        assertEquals("ab", StringFunctions.longestCommonPrefix(List.of("abc", "ab")));
    }
}
