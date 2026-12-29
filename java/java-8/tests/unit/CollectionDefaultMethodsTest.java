package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java8.collections.CollectionDefaultMethodsExample;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link CollectionDefaultMethodsExample}: Map and Collection default methods,
 * including the "null removes the entry" rule of compute and merge.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CollectionDefaultMethodsTest {

    @Test
    void getOrDefaultForMissingKey() {
        Map<String, Integer> stock = new HashMap<>();
        stock.put("pen", 3);
        assertEquals(3, CollectionDefaultMethodsExample.stockOf(stock, "pen"));
        assertEquals(0, CollectionDefaultMethodsExample.stockOf(stock, "ink"));
    }

    @Test
    void computeIfAbsentBuildsMultimap() {
        assertEquals("{a=[ant, ape], b=[bee]}",
                CollectionDefaultMethodsExample.groupByFirstLetter(Arrays.asList("ant", "bee", "ape")).toString());
    }

    @Test
    void mergeCountsAndTakeOneRemovesAtZero() {
        assertEquals("{a=2, b=1}", CollectionDefaultMethodsExample.wordCount(Arrays.asList("a", "b", "a")).toString());
        Map<String, Integer> stock = new TreeMap<>();
        stock.put("pen", 1);
        assertEquals("{}", CollectionDefaultMethodsExample.takeOne(stock, "pen").toString());
        stock.put("pen", 0);
        assertEquals("{}", CollectionDefaultMethodsExample.takeOne(stock, "pen").toString(),
                "taking from an empty entry must not leave a negative count");
        // merge on an absent key would insert the given value (1) and create stock out of nothing.
        assertEquals("{}", CollectionDefaultMethodsExample.takeOne(new TreeMap<String, Integer>(), "ink").toString());
    }

    @Test
    void computeVariantsAndConditionalUpdates() {
        assertEquals(Arrays.asList("computeIfPresent: {a=11}", "compute twice on b: {a=11, b=2}",
                "compute -> null removes a: {b=2}"), CollectionDefaultMethodsExample.computeVariants());
        List<String> log = CollectionDefaultMethodsExample.conditionalUpdates();
        assertEquals("putIfAbsent again -> v1 {k=v1}", log.get(1));
        assertEquals("remove(k, v3) -> true {}", log.get(5));
    }

    @Test
    void replaceAllAndForEach() {
        Map<String, Integer> prices = new TreeMap<>();
        prices.put("a", 100);
        assertEquals(Arrays.asList("a=110"), CollectionDefaultMethodsExample.raiseAllPrices(prices));
    }

    @Test
    void listDefaultMethods() {
        assertEquals(Arrays.asList("removeIf(even): [5, 3, 1]", "replaceAll(square): [25, 9, 1]",
                "sort(natural): [1, 9, 25]", "forEachRemaining after first: 9 25"),
                CollectionDefaultMethodsExample.listMethods(Arrays.asList(5, 2, 3, 8, 1)));
        assertEquals("UnsupportedOperationException", CollectionDefaultMethodsExample.removeIfOnFixedSizeList());
    }
}
