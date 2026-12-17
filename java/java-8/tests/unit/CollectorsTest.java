package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java8.collectors.CollectorsExample;
import com.tutorials.java8.collectors.CollectorsExample.Sale;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link CollectorsExample}: grouping, partitioning, joining, toMap merge rules
 * and post-processing.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CollectorsTest {

    private final List<Sale> sales = CollectorsExample.sampleSales();

    @Test
    void groupingByWithDownstreamCollectors() {
        assertEquals("{east=1, north=3, south=2}", CollectorsExample.countByRegion(sales).toString());
        assertEquals("{east=[lamp], north=[book, lamp, pen], south=[book, pen]}",
                CollectorsExample.productsByRegion(sales).toString());
        assertEquals(60.0, CollectorsExample.revenueByProduct(sales).get("book"), 1e-9);
    }

    @Test
    void partitioningByAlwaysHasBothKeys() {
        Map<Boolean, List<String>> none = CollectorsExample.partitionByRevenue(sales, 1_000);
        assertEquals(Collections.emptyList(), none.get(true)); // present even though empty
        assertEquals(6, none.get(false).size());
    }

    @Test
    void joiningWithPrefixAndSuffix() {
        assertEquals("{book | lamp | pen}", CollectorsExample.productList(sales));
        assertEquals("{}", CollectorsExample.productList(Collections.<Sale>emptyList()));
    }

    @Test
    void toMapMergeFunctionResolvesDuplicates() {
        assertEquals("{book=5, lamp=3, pen=14}", CollectorsExample.quantityByProduct(sales).toString());
    }

    @Test
    void toMapWithoutMergeThrowsOnDuplicateKey() {
        assertThrows(IllegalStateException.class, () -> CollectorsExample.quantityByProductNoMerge(sales));
        // Unique keys are fine.
        assertEquals(1, CollectorsExample.quantityByProductNoMerge(
                Arrays.asList(new Sale("x", "only", 1, 1.0))).size());
    }

    @Test
    void collectingAndThenMakesResultUnmodifiable() {
        List<String> regions = CollectorsExample.unmodifiableRegions(sales);
        assertEquals(Arrays.asList("east", "north", "south"), regions);
        assertThrows(UnsupportedOperationException.class, () -> regions.add("west"));
    }

    @Test
    void summarizingAndMultiLevelGrouping() {
        assertEquals(171.0, CollectorsExample.revenueStats(sales).getSum(), 1e-9);
        assertEquals(10, (int) CollectorsExample.quantityByRegionAndProduct(sales).get("north").get("pen"));
    }

    @Test
    void customMergeFunctionCanReportDuplicates() {
        assertEquals("{1=a, 2=bb}", CollectorsExample.indexByLength(Arrays.asList("a", "bb")).toString());
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> CollectorsExample.indexByLength(Arrays.asList("ab", "cd")));
        assertEquals("two words of length 2: ab, cd", e.getMessage());
    }
}
