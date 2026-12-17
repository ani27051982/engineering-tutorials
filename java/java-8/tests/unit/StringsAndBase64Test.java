package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java8.base64.Base64Example;
import com.tutorials.java8.strings.StringJoinExample;
import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StringJoinExample} and {@link Base64Example}: two small text utilities
 * that Java 8 finally put into the JDK.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StringsAndBase64Test {

    @Test
    void stringJoinVariants() {
        assertEquals("a, b", StringJoinExample.joinVarargs(", ", "a", "b"));
        assertEquals("", StringJoinExample.joinVarargs(", "));
        assertEquals("usr/bin", StringJoinExample.joinPath(Arrays.asList("usr", "bin")));
        assertEquals("a-null-c", StringJoinExample.joinWithNullElement());
        assertThrows(NullPointerException.class, () -> String.join(null, "a"));
    }

    @Test
    void stringJoinerPrefixSuffixEmptyValueAndMerge() {
        assertEquals("[x]", StringJoinExample.bracketed(Arrays.asList("x")));
        assertEquals("EMPTY", StringJoinExample.bracketed(Collections.<String>emptyList()));
        assertEquals("{apple, pear, kale+leek}", StringJoinExample.merged());
        assertEquals("a,b", StringJoinExample.csvOfNonBlank(Arrays.asList(" ", "a", null, "b")));
    }

    @Test
    void base64RoundTripIncludingNonAscii() {
        String text = "Java 8 \u2615 caf\u00e9";
        assertEquals(text, Base64Example.decode(Base64Example.encode(text)));
        assertEquals("YWJj", Base64Example.encode("abc"));
        assertEquals("", Base64Example.encode(""));
    }

    @Test
    void urlAlphabetAndPadding() {
        assertEquals("basic=+/+/, url=-_-_", Base64Example.basicVersusUrl());
        assertEquals("AQIDBA", Base64Example.urlSafeNoPadding(new byte[] {1, 2, 3, 4}));
    }

    @Test
    void mimeSplitsLinesAndBasicDecoderRejectsJunk() {
        assertEquals(1, Base64Example.mimeLineCount(57));  // 57 bytes -> exactly 76 chars, one line
        assertEquals(2, Base64Example.mimeLineCount(58));
        assertThrows(IllegalArgumentException.class, () -> Base64Example.decode("abc*"));
    }
}
