package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java9.optional.OptionalAdditionsExample;
import com.tutorials.java9.streams.StreamAdditionsExample;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StreamAdditionsExample} and {@link OptionalAdditionsExample}:
 * takeWhile/dropWhile, the three-argument iterate, ofNullable, Collectors.filtering/flatMapping,
 * and Optional.or / ifPresentOrElse / stream.
 *
 * <p>The edge cases matter most here: takeWhile stops at the FIRST failing element (unlike
 * filter), and filtering inside groupingBy keeps keys whose group ends up empty.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StreamAndOptionalAdditionsTest {

    private static final List<Integer> TEMPS = List.of(21, 24, 29, 31, 27, 22);

    @Test
    void takeWhileStopsAtFirstFailureButFilterDoesNot() {
        assertEquals(List.of(21, 24, 29), StreamAdditionsExample.takeWhileBelow30(TEMPS));
        assertEquals(List.of(21, 24, 29, 27, 22), StreamAdditionsExample.filterBelow30(TEMPS));
        assertEquals(List.of(), StreamAdditionsExample.takeWhileBelow30(List.of(40, 1)));
    }

    @Test
    void dropWhileSkipsOnlyTheLeadingRun() {
        assertEquals(List.of("data 1", "# inline"),
                StreamAdditionsExample.skipLeadingComments(List.of("# a", "data 1", "# inline")));
        assertEquals(List.of(), StreamAdditionsExample.skipLeadingComments(List.of("# only")));
    }

    @Test
    void threeArgumentIterateIsAForLoop() {
        assertEquals(List.of(1, 2, 4, 8), StreamAdditionsExample.powersOfTwoBelow(10));
        assertEquals(List.of(), StreamAdditionsExample.powersOfTwoBelow(1)); // seed fails the test
        assertArrayEquals(new int[] {0, 3, 6, 9}, StreamAdditionsExample.range(0, 10, 3));
        assertArrayEquals(new int[0], StreamAdditionsExample.range(5, 5, 1));
    }

    @Test
    void ofNullableDropsMissingValues() {
        assertEquals(List.of("a@x.org"), StreamAdditionsExample.knownEmails(List.of(1, 2), Map.of(1, "a@x.org")));
    }

    @Test
    void filteringInsideGroupingByKeepsEmptyGroups() {
        List<String> orders = List.of("ann:50", "bob:150");
        Map<String, List<Integer>> inside = StreamAdditionsExample.bigOrdersPerCustomer(orders);
        Map<String, List<Integer>> before = StreamAdditionsExample.bigOrdersFilterFirst(orders);
        assertEquals(List.of(), inside.get("ann"));
        assertTrue(!before.containsKey("ann"));
        assertEquals(List.of(150), before.get("bob"));
    }

    @Test
    void flatMappingMergesNestedValues() {
        Map<String, Set<String>> tags = StreamAdditionsExample.tagsPerAuthor(List.of("ann:java,jvm", "ann:jvm,gc"));
        assertEquals(Set.of("gc", "java", "jvm"), new TreeSet<>(tags.get("ann")));
    }

    @Test
    void optionalOrTriesSourcesLazilyInOrder() {
        List<String> trace = new ArrayList<>();
        assertEquals(Optional.of("from-cache"), OptionalAdditionsExample.lookup("k1", trace));
        assertEquals(List.of("cache"), trace); // the db supplier was never called
        trace.clear();
        assertEquals(Optional.empty(), OptionalAdditionsExample.lookup("x", trace));
        assertEquals(List.of("cache", "db"), trace);
    }

    @Test
    void ifPresentOrElseAndStream() {
        assertEquals("got a", OptionalAdditionsExample.describe(Optional.of("a")));
        assertEquals("nothing", OptionalAdditionsExample.describe(Optional.empty()));
        assertEquals(List.of("from-cache", "from-db"), OptionalAdditionsExample.foundValues(List.of("k1", "x", "k2")));
        assertEquals(5, OptionalAdditionsExample.sumOf(OptionalInt.of(5)));
        assertEquals(0, OptionalAdditionsExample.sumOf(OptionalInt.empty()));
    }
}
