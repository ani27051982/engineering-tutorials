package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java8.methodreferences.MethodReferencesExample;
import com.tutorials.java8.streams.StreamsExample;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 2: named tests that pin Java 8 behaviour which is easy to get wrong or
 * to break while refactoring. Each test name says what it guards.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    @Test
    void streamCannotBeReusedAfterTerminalOperation() {
        Stream<String> s = Stream.of("a");
        s.count();
        assertThrows(IllegalStateException.class, s::count);
    }

    @Test
    void intermediateOperationsDoNothingWithoutTerminalOperation() {
        AtomicInteger calls = new AtomicInteger();
        Stream.of(1, 2, 3).map(calls::addAndGet); // no terminal op: the map function never runs
        assertEquals(0, calls.get());
    }

    @Test
    void toMapWithoutMergeFunctionThrowsOnDuplicateKeys() {
        assertThrows(IllegalStateException.class,
                () -> Stream.of("aa", "bb").collect(Collectors.toMap(String::length, s -> s)));
    }

    @Test
    void toMapRejectsNullValuesEvenThoughHashMapAllowsThem() {
        // Collectors.toMap uses Map.merge internally, and merge forbids null values.
        assertThrows(NullPointerException.class,
                () -> Stream.of("a").collect(Collectors.toMap(s -> s, s -> (String) null)));
    }

    @Test
    void optionalOfNullThrowsButOfNullableDoesNot() {
        assertThrows(NullPointerException.class, () -> Optional.of(null));
        assertFalse(Optional.ofNullable(null).isPresent());
    }

    @Test
    void optionalOrElseEvaluatesItsArgumentEvenWhenPresent() {
        AtomicInteger calls = new AtomicInteger();
        Optional.of("x").orElse(String.valueOf(calls.incrementAndGet()));
        assertEquals(1, calls.get());
    }

    @Test
    void computeIfAbsentDoesNotStoreNullResult() {
        Map<String, String> m = new HashMap<>();
        assertNull(m.computeIfAbsent("k", k -> null));
        assertFalse(m.containsKey("k"));
    }

    @Test
    void mergeReturningNullRemovesTheEntry() {
        Map<String, Integer> m = new HashMap<>();
        m.put("k", 1);
        m.merge("k", 1, (a, b) -> null);
        assertFalse(m.containsKey("k"));
    }

    @Test
    void arrayListForEachDetectsConcurrentModification() {
        List<Integer> list = new ArrayList<>(Arrays.asList(1, 2, 3));
        assertThrows(ConcurrentModificationException.class, () -> list.forEach(list::add));
    }

    @Test
    void localDatePlusReturnsNewInstanceAndLeavesOriginalUnchanged() {
        LocalDate d = LocalDate.of(2014, 3, 18);
        LocalDate next = d.plusDays(1);
        assertEquals(LocalDate.of(2014, 3, 18), d);
        assertEquals(LocalDate.of(2014, 3, 19), next);
    }

    @Test
    void strictResolverRejectsYearOfEraPatternWithoutEra() {
        // "yyyy" is year-of-era; in STRICT mode it needs an era field ("G"), so parsing fails.
        DateTimeFormatter yyyy = DateTimeFormatter.ofPattern("yyyy-MM-dd").withResolverStyle(ResolverStyle.STRICT);
        assertThrows(DateTimeParseException.class, () -> LocalDate.parse("2014-03-18", yyyy));
        // "uuuu" (proleptic year) works.
        DateTimeFormatter uuuu = DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);
        assertEquals(LocalDate.of(2014, 3, 18), LocalDate.parse("2014-03-18", uuuu));
    }

    @Test
    void demosPrintTheSameTextUnderATurkishDefaultLocale() {
        // In Turkish the upper case of "i" is a dotted capital I, so "filter" would not become "FILTER".
        Locale original = Locale.getDefault();
        Locale.setDefault(new Locale("tr", "TR"));
        try {
            Golden.assertMatches("streams", Golden.capture(StreamsExample::demo));
            Golden.assertMatches("method-references", Golden.capture(MethodReferencesExample::demo));
            assertEquals(Arrays.asList("in", "it"), StreamsExample.distinctWords(Arrays.asList("IN it", "In IT")));
        } finally {
            Locale.setDefault(original);
        }
    }

    @Test
    void localDateMonthsAreOneBased() {
        assertEquals(3, LocalDate.of(2014, 3, 18).getMonthValue()); // Calendar.MARCH was 2
    }

    @Test
    void base64MimeEncoderWrapsAt76CharactersWithCrlf() {
        String mime = Base64.getMimeEncoder().encodeToString(new byte[60]); // 80 chars of output
        assertEquals(76, mime.indexOf("\r\n"));
    }

    @Test
    void base64BasicDecoderRejectsLineBreaks() {
        assertThrows(IllegalArgumentException.class, () -> Base64.getDecoder().decode("YWJj\r\nYWJj"));
    }

    @Test
    void completableFutureJoinWrapsFailureInCompletionException() {
        CompletableFuture<Object> f = CompletableFuture.supplyAsync(() -> {
            throw new IllegalArgumentException("bad");
        });
        CompletionException e = assertThrows(CompletionException.class, f::join);
        assertTrue(e.getCause() instanceof IllegalArgumentException);
    }

    @Test
    void mathAddExactOverflowThrowsInsteadOfWrapping() {
        assertThrows(ArithmeticException.class, () -> Math.addExact(Long.MAX_VALUE, 1L));
    }

    @Test
    void floorModIsNonNegativeForPositiveDivisor() {
        assertEquals(6, Math.floorMod(-1, 7));
        assertEquals(-1, -1 % 7);
    }

    @Test
    void stringJoinerEmptyValueOnlyWhenNothingAdded() {
        java.util.StringJoiner j = new java.util.StringJoiner(",", "[", "]").setEmptyValue("none");
        assertEquals("none", j.toString());
        assertEquals("[]", j.add("").toString()); // adding an empty string counts as an element
    }

    @Test
    void collectorsToListPreservesEncounterOrderInParallel() {
        List<Integer> expected = new ArrayList<>();
        for (int i = 0; i < 10_000; i++) {
            expected.add(i);
        }
        assertEquals(expected, expected.parallelStream().collect(Collectors.toList()));
    }

    @Test
    void groupingByDownstreamCountingReturnsLongNotInteger() {
        Map<Integer, Long> m = Stream.of("a", "b").collect(Collectors.groupingBy(String::length, Collectors.counting()));
        assertEquals(Long.valueOf(2L), m.get(1));
    }
}
