package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java9.apiadditions.TextAdditionsExample;
import com.tutorials.java9.apiadditions.TimeAndMathAdditionsExample;
import com.tutorials.java9.arrays.ArraysAdditionsExample;
import com.tutorials.java9.io.InputStreamAdditionsExample;
import com.tutorials.java9.objects.ObjectsAdditionsExample;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the smaller Java 9 library additions: Matcher.results/replaceAll(Function),
 * Scanner.tokens/findAll, LocalDate.datesUntil, Duration parts, Math.fma, BigInteger.sqrt,
 * Arrays.equals/compare/mismatch, Objects.requireNonNullElse/checkIndex and
 * InputStream.transferTo/readAllBytes/readNBytes.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ApiAdditionsTest {

    @Test
    void matcherResultsAndReplaceAllWithFunction() {
        String text = "Order 66 shipped 3 items";
        assertEquals(List.of(66, 3), TextAdditionsExample.numbers(text));
        assertEquals(List.of("6-8", "17-18"), TextAdditionsExample.spans(text));
        assertEquals("Order 132 shipped 6 items", TextAdditionsExample.doubleNumbers(text));
        assertEquals(List.of(), TextAdditionsExample.numbers("no digits"));
    }

    @Test
    void templateExpansionMarksMissingKeys() {
        assertEquals("Hi Ada (?x?)", TextAdditionsExample.expand("Hi ${name} (${x})", Map.of("name", "Ada")));
    }

    @Test
    void scannerTokensAndFindAll() {
        assertEquals(List.of("JAVA", "NINE"), TextAdditionsExample.tokens("  java \n nine "));
        assertEquals(List.of("a@b.io"), TextAdditionsExample.emails("x a@b.io y"));
    }

    @Test
    void datesUntilIsHalfOpen() {
        List<LocalDate> days = TimeAndMathAdditionsExample.weekdays(LocalDate.of(2017, 9, 22), LocalDate.of(2017, 9, 26));
        assertEquals(List.of(LocalDate.of(2017, 9, 22), LocalDate.of(2017, 9, 25)), days); // 26th excluded
        assertEquals(List.of(), TimeAndMathAdditionsExample.monthly(LocalDate.of(2018, 1, 1), LocalDate.of(2018, 1, 1)));
    }

    @Test
    void durationPartsAndDivision() {
        assertEquals("0d 00h 01m 05s", TimeAndMathAdditionsExample.humanize(Duration.ofSeconds(65)));
        assertEquals(8, TimeAndMathAdditionsExample.slots(Duration.ofMinutes(130), Duration.ofMinutes(15)));
        assertThrows(ArithmeticException.class,
                () -> TimeAndMathAdditionsExample.slots(Duration.ofMinutes(1), Duration.ZERO));
    }

    @Test
    void fmaAndExactRoots() {
        assertTrue(TimeAndMathAdditionsExample.fusedMultiplyAdd().contains("separate=0.0"));
        assertTrue(TimeAndMathAdditionsExample.bigRoots().contains("BigInteger.sqrt(10^40+1)=100000000000000000000"));
        assertEquals(List.of("x", "y", "z"), TimeAndMathAdditionsExample.legacyEnumeration());
    }

    @Test
    void arraysCompareAndMismatch() {
        assertTrue(ArraysAdditionsExample.sliceEquals(new int[] {9, 1, 2, 9}, new int[] {1, 2, 7}));
        assertEquals(-1, ArraysAdditionsExample.compareSign(new int[] {1, 2}, new int[] {1, 3}));
        assertEquals(-1, ArraysAdditionsExample.compareSign(new int[] {1, 2}, new int[] {1, 2, 0})); // prefix is smaller
        assertEquals(0, ArraysAdditionsExample.compareSign(new int[0], new int[0]));
        assertEquals(5, ArraysAdditionsExample.firstDifference("release", "relearn"));
        assertEquals(-1, ArraysAdditionsExample.firstDifference("same", "same"));
        assertEquals("compare=-1, compareUnsigned=1", ArraysAdditionsExample.signedVersusUnsigned());
    }

    @Test
    void arraysEqualsRangeChecksBounds() {
        assertThrows(ArrayIndexOutOfBoundsException.class,
                () -> Arrays.equals(new int[] {1}, 0, 5, new int[] {1}, 0, 1));
    }

    @Test
    void objectsDefaultsAndIndexChecks() {
        assertEquals("anonymous", ObjectsAdditionsExample.displayName(null));
        List<String> calls = new ArrayList<>();
        assertEquals("x", ObjectsAdditionsExample.settingOrDefault("x", calls));
        assertEquals(0, calls.size()); // supplier not called when a value exists
        assertEquals("default-setting", ObjectsAdditionsExample.settingOrDefault(null, calls));
        assertEquals(1, calls.size());
        ObjectsAdditionsExample.Buffer b = new ObjectsAdditionsExample.Buffer(1, 2, 3, 4);
        assertEquals(5, b.sum(1, 3));
        assertEquals(7, b.sumSlice(2, 2));
        assertThrows(IndexOutOfBoundsException.class, () -> b.get(4));
        assertThrows(IndexOutOfBoundsException.class, () -> b.get(-1));
        assertThrows(NullPointerException.class, () -> Objects.requireNonNullElse(null, null));
    }

    @Test
    void inputStreamTransferAndReadAll() {
        assertEquals("9 / stream me", InputStreamAdditionsExample.copy("stream me"));
        assertEquals("trickle", InputStreamAdditionsExample.readAll("trickle", 2));
        assertEquals("", InputStreamAdditionsExample.readAll("", 3));
        assertEquals("read=3, readNBytes=8, then 2, then 0", InputStreamAdditionsExample.readVersusReadNBytes());
    }
}
