package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java16.streams.StreamsExample;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StreamsExample}: Stream.toList semantics and the mapMulti variants.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StreamsExampleTest {

    @Test
    void toListIsUnmodifiable() {
        List<String> list = StreamsExample.upperCase(List.of("x"));
        assertEquals(List.of("X"), list);
        assertThrows(UnsupportedOperationException.class, () -> list.add("y"));
        assertThrows(UnsupportedOperationException.class, () -> list.set(0, "y"));
    }

    @Test
    void toListAcceptsNull() {
        List<String> list = StreamsExample.withNulls();
        assertEquals(3, list.size());
        assertNull(list.get(1));
    }

    @Test
    void mapMultiFlattensAnyDepth() {
        assertEquals(List.of(1, 2, 3), StreamsExample.flatten(List.of(List.of(List.of(1)), 2, List.of(), 3)));
        assertEquals(List.of(), StreamsExample.flatten(List.of("a", List.of("b"))));
    }

    @Test
    void mapMultiCanEmitZeroOrMany() {
        assertEquals(List.of("a", "a", "a"), StreamsExample.explodeOrders(List.of("a:3", "b:0")));
        assertThrows(NumberFormatException.class, () -> StreamsExample.explodeOrders(List.of("a:x")));
    }

    @Test
    void primitiveVariants() {
        assertEquals(0, StreamsExample.digitSum(List.of()));
        assertEquals(45, StreamsExample.digitSum(List.of("123456789")));
        assertArrayEquals(new int[0], StreamsExample.plusMinus(0));
        assertArrayEquals(new int[]{1, -1}, StreamsExample.plusMinus(1));
    }
}
