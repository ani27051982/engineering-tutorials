package unit.datastructures.string;

import datastructures.string.TextBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * Unit tests for {@link TextBuilder}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TextBuilderTest {

    @Test
    void emptyBuilder() {
        TextBuilder b = new TextBuilder();
        assertEquals(0, b.length());
        assertEquals(16, b.capacity());
        assertEquals("", b.toString());
        assertThrows(IndexOutOfBoundsException.class, () -> b.charAt(0));
        b.delete(0, 0);
        b.reverse();
        assertEquals("", b.toString());
    }

    @Test
    void appendInsertDelete() {
        TextBuilder b = new TextBuilder();
        b.append("hello");
        b.append("");
        b.insert(0, ">");
        b.insert(6, " world");
        b.insert(1, "");
        assertEquals(">hello world", b.toString());
        b.delete(0, 1);
        b.delete(5, 11);
        assertEquals("hello", b.toString());
        assertEquals('e', b.charAt(1));
        b.reverse();
        assertEquals("olleh", b.toString());
    }

    @Test
    @DisplayName("bad indices throw and change nothing")
    void errors() {
        TextBuilder b = new TextBuilder();
        b.append("abc");
        assertThrows(IndexOutOfBoundsException.class, () -> b.insert(4, "x"));
        assertThrows(IndexOutOfBoundsException.class, () -> b.insert(-1, "x"));
        assertThrows(IndexOutOfBoundsException.class, () -> b.delete(2, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> b.delete(0, 4));
        assertThrows(IndexOutOfBoundsException.class, () -> b.delete(-1, 1));
        assertThrows(IndexOutOfBoundsException.class, () -> b.charAt(3));
        assertEquals("abc", b.toString());
    }

    @Test
    @DisplayName("capacity doubles until the text fits and survives clear()")
    void growth() {
        TextBuilder b = new TextBuilder();
        b.append("x".repeat(16));
        assertEquals(16, b.capacity());
        b.append("y");
        assertEquals(32, b.capacity());
        b.append("z".repeat(100)); // 117 needs two more doublings past 64
        assertEquals(128, b.capacity());
        b.clear();
        assertEquals(0, b.length());
        assertEquals(128, b.capacity());
    }

    @Test
    @DisplayName("the growth rule stops at the largest array instead of wrapping to 0")
    void growthNearTheLargestArray() {
        assertEquals(16, TextBuilder.newCapacity(16, 0));
        assertEquals(16, TextBuilder.newCapacity(16, 16));
        assertEquals(32, TextBuilder.newCapacity(16, 17));
        assertEquals(1 << 30, TextBuilder.newCapacity(16, 1 << 30));
        // Doubling 2^30 as an int gives -2^31, then 0, and 0 * 2 stays 0: the loop would never end.
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            assertEquals(TextBuilder.MAX_CAPACITY, TextBuilder.newCapacity(16, (1 << 30) + 1));
            assertEquals(TextBuilder.MAX_CAPACITY, TextBuilder.newCapacity(1 << 30, TextBuilder.MAX_CAPACITY));
            assertEquals(TextBuilder.MAX_CAPACITY,
                    TextBuilder.newCapacity(TextBuilder.MAX_CAPACITY, TextBuilder.MAX_CAPACITY));
        });
    }

    @Test
    @DisplayName("text longer than any array is refused, also when the length no longer fits an int")
    void tooLongForAnyArray() {
        for (long needed : new long[] {TextBuilder.MAX_CAPACITY + 1L, 1L << 31, 2L * Integer.MAX_VALUE}) {
            assertTimeoutPreemptively(Duration.ofSeconds(5), () ->
                    assertThrows(OutOfMemoryError.class, () -> TextBuilder.newCapacity(16, needed)));
        }
    }

    @Test
    @DisplayName("random edits agree with java.lang.StringBuilder")
    void matchesStringBuilder() {
        Random random = new Random(2);
        TextBuilder b = new TextBuilder();
        StringBuilder model = new StringBuilder();
        for (int step = 0; step < 2000; step++) {
            String piece = "abcdef".substring(0, random.nextInt(6));
            switch (random.nextInt(4)) {
                case 0 -> {
                    b.append(piece);
                    model.append(piece);
                }
                case 1 -> {
                    int i = random.nextInt(model.length() + 1);
                    b.insert(i, piece);
                    model.insert(i, piece);
                }
                case 2 -> {
                    int start = random.nextInt(model.length() + 1);
                    int end = start + random.nextInt(model.length() - start + 1);
                    b.delete(start, end);
                    model.delete(start, end);
                }
                default -> {
                    b.reverse();
                    model.reverse();
                }
            }
        }
        assertEquals(model.toString(), b.toString());
    }
}
