package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java15.smallapis.SmallApisExample;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link SmallApisExample}: absExact, TreeMap merge, NoSuchElementException with a
 * cause, monetary grouping separators, Unicode 13 blocks and Lookup.ensureInitialized.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SmallApisExampleTest {

    @Test
    void absExactNormalAndOverflow() {
        assertEquals(5, SmallApisExample.safeAbs(-5));
        assertEquals(Integer.MAX_VALUE, SmallApisExample.safeAbs(-Integer.MAX_VALUE));
        assertThrows(ArithmeticException.class, () -> SmallApisExample.safeAbs(Integer.MIN_VALUE));
        assertThrows(ArithmeticException.class, () -> Math.absExact(Long.MIN_VALUE));
    }

    @Test
    void treeMapMergeCountsInSortedOrder() {
        assertEquals(Map.of("a", 2, "b", 1), SmallApisExample.countWords(List.of("a", "b", "a")));
        assertEquals("[x, y]", SmallApisExample.countWords(List.of("y", "x")).keySet().toString());
        assertTrue(SmallApisExample.countWords(List.of()).isEmpty());
    }

    @Test
    void noSuchElementCarriesItsCause() {
        Iterator<String> it = SmallApisExample.strictIterator(List.of());
        NoSuchElementException e = assertThrows(NoSuchElementException.class, it::next);
        assertEquals("no element at position 0", e.getMessage());
        assertInstanceOf(IndexOutOfBoundsException.class, e.getCause());
    }

    @Test
    void monetaryGroupingSeparators() {
        assertEquals(',', SmallApisExample.monetaryGrouping(Locale.US));
        assertEquals('.', SmallApisExample.monetaryGrouping(Locale.GERMANY));
    }

    @Test
    void unicode13Block() {
        assertEquals("SYMBOLS_FOR_LEGACY_COMPUTING", SmallApisExample.blockOf(0x1FB00));
        assertEquals("BASIC_LATIN", SmallApisExample.blockOf('A'));
    }

    @Test
    void ensureInitializedRunsStaticInitializer() {
        assertTrue(SmallApisExample.initializeOnPurpose());
    }
}
